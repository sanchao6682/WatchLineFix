package com.watchlinefix.wear

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File

data class WatchInstallerApp(
    val packageName: String,
    val displayName: String
)

sealed interface WatchInstallLaunchResult {
    data class OpenedInstaller(val appName: String, val savedFileName: String) : WatchInstallLaunchResult
    data class NeedInstallerTool(val savedFileName: String) : WatchInstallLaunchResult
    data class Failed(val reason: String) : WatchInstallLaunchResult
}

/**
 * 將內嵌於手機 APK assets/ 內的手錶端正式版 APK 匯出至手機「下載」資料夾，
 * 並一鍵呼叫已安裝的手錶安裝工具（Wear Installer 2 / GeminiMan / Bugjaeger）或透過系統分享傳送。
 * 全程 100% 離線，不需 INTERNET 或額外儲存空間權限。
 */
object WatchApkExporter {
    const val ASSET_FILE_NAME = "WatchLineFix-Watch.apk"
    const val EXPORT_FILE_NAME = "WatchLineFix-Watch-v1.0.1.apk"
    const val RECOMMENDED_INSTALLER_PKG = "org.freepoc.wearinstaller2"

    private val knownInstallers = listOf(
        WatchInstallerApp("org.freepoc.wearinstaller2", "Wear Installer 2"),
        WatchInstallerApp("com.geminiman.wearosmanager", "GeminiMan WearOS Manager"),
        WatchInstallerApp("eu.sisik.hackendebug", "Bugjaeger")
    )

    fun hasEmbeddedWatchApk(context: Context): Boolean {
        return runCatching {
            context.assets.open(ASSET_FILE_NAME).use { true }
        }.getOrDefault(false)
    }

    fun findInstalledHelper(context: Context): WatchInstallerApp? {
        val pm = context.packageManager
        return knownInstallers.firstOrNull { app ->
            pm.getLaunchIntentForPackage(app.packageName) != null
        }
    }

    fun exportToDownloadsAndLaunch(context: Context): WatchInstallLaunchResult {
        val exported = exportToDownloads(context)
        if (exported.isFailure) {
            return WatchInstallLaunchResult.Failed(exported.exceptionOrNull()?.message ?: "匯出失敗")
        }

        val helper = findInstalledHelper(context)
        if (helper != null) {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(helper.packageName)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (launchIntent != null) {
                runCatching { context.startActivity(launchIntent) }
                return WatchInstallLaunchResult.OpenedInstaller(helper.displayName, EXPORT_FILE_NAME)
            }
        }
        return WatchInstallLaunchResult.NeedInstallerTool(EXPORT_FILE_NAME)
    }

    fun exportToDownloads(context: Context): Result<String> {
        return runCatching {
            if (!hasEmbeddedWatchApk(context)) {
                error("此安裝包未內嵌手錶端 APK")
            }
            val resolver = context.contentResolver

            // 移除先前匯出的同名舊檔，避免下載資料夾累積 (1)(2) 重複檔
            runCatching {
                resolver.delete(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    "${MediaStore.Downloads.DISPLAY_NAME} = ?",
                    arrayOf(EXPORT_FILE_NAME)
                )
            }

            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, EXPORT_FILE_NAME)
                put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("無法建立下載檔案")

            resolver.openOutputStream(uri)?.use { out ->
                context.assets.open(ASSET_FILE_NAME).use { input ->
                    input.copyTo(out)
                }
            } ?: error("無法寫入下載檔案")

            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)

            // 同步寫一份到 app cache 供 FileProvider 分享使用
            prepareCacheApkFile(context)
            EXPORT_FILE_NAME
        }
    }

    fun shareEmbeddedWatchApk(context: Context): Boolean {
        return runCatching {
            val file = prepareCacheApkFile(context)
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.android.package-archive"
                putExtra(Intent.EXTRA_STREAM, contentUri)
                putExtra(Intent.EXTRA_SUBJECT, EXPORT_FILE_NAME)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(shareIntent, "傳送或以安裝工具開啟手錶端 APK")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    fun openWearInstallerInPlayStore(context: Context): Boolean {
        val marketIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("market://details?id=$RECOMMENDED_INSTALLER_PKG")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val webIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://play.google.com/store/apps/details?id=$RECOMMENDED_INSTALLER_PKG")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(marketIntent)
            true
        }.getOrElse {
            runCatching {
                context.startActivity(webIntent)
                true
            }.getOrDefault(false)
        }
    }

    private fun prepareCacheApkFile(context: Context): File {
        val dir = File(context.cacheDir, "watch_apk").apply { mkdirs() }
        val file = File(dir, EXPORT_FILE_NAME)
        context.assets.open(ASSET_FILE_NAME).use { input ->
            file.outputStream().use { out ->
                input.copyTo(out)
            }
        }
        return file
    }
}
