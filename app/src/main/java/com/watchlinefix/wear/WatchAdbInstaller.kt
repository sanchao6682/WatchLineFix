package com.watchlinefix.wear

import android.content.Context
import android.os.Build
import android.util.Log
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbAuthenticationFailedException
import io.github.muntashirakon.adb.AdbPairingRequiredException
import io.github.muntashirakon.adb.LocalServices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

data class WatchInstallProgress(
    val message: String,
    val fraction: Float? = null
)

sealed interface WatchAdbInstallOutcome {
    data class Success(val deviceModel: String?) : WatchAdbInstallOutcome
    data class PairingRequired(val reason: String) : WatchAdbInstallOutcome
    data class Failed(val reason: String) : WatchAdbInstallOutcome
}

private class WatchAdbConnectionManager(context: Context) : AbsAdbConnectionManager() {
    private val identity = SelfSignedCertGenerator.loadOrCreateIdentity(context.applicationContext)

    init {
        setApi(Build.VERSION.SDK_INT.coerceAtLeast(30))
        setTimeout(15L, TimeUnit.SECONDS)
        setThrowOnUnauthorised(true)
    }

    override fun getPrivateKey(): PrivateKey = identity.privateKey

    override fun getCertificate(): Certificate = identity.certificate

    override fun getDeviceName(): String = "WatchLineFix"
}

/**
 * 內建於 WatchLineFix 手機端的 Galaxy Watch 無線安裝器（取代 Wear Installer 2）：
 * 1. 強制驗證目標 IP 必須為區域網路私網 IP，絕不連向外部網路。
 * 2. 支援 Android 11+ / Wear OS TLSv1.3 無線偵錯配對（SPAKE2）與連線。
 * 3. 使用 ADB `sync:` 傳送內嵌手錶 APK（同 `adb install --no-streaming`）並執行 `pm install -r`，
 *    實測在 Galaxy Watch Ultra 2 上穩定且僅需約 1~2 秒，安裝完成後自動開啟手錶端設定頁。
 */
object WatchAdbInstaller {
    private const val TAG = "WatchAdbInstaller"
    private const val REMOTE_TMP_APK = "/data/local/tmp/WatchLineFix-Watch.apk"
    private const val SYNC_CHUNK_BYTES = 32 * 1024

    fun isPrivateLanHost(rawHost: String): Boolean {
        val host = rawHost.trim()
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        val a = octets[0]
        val b = octets[1]
        return when {
            a == 10 -> true // 10.0.0.0/8
            a == 172 && b in 16..31 -> true // 172.16.0.0/12
            a == 192 && b == 168 -> true // 192.168.0.0/16
            a == 169 && b == 254 -> true // 169.254.0.0/16 link-local
            else -> false
        }
    }

    fun parseHostPort(raw: String): Pair<String, Int>? {
        val trimmed = raw.trim()
        val idx = trimmed.lastIndexOf(':')
        if (idx <= 0 || idx >= trimmed.lastIndex) return null
        val host = trimmed.substring(0, idx).trim()
        val port = trimmed.substring(idx + 1).trim().toIntOrNull() ?: return null
        if (!isPrivateLanHost(host) || port !in 1..65535) return null
        return host to port
    }

    suspend fun pairOnly(
        context: Context,
        pairingHost: String,
        pairingPort: Int,
        pairingCode: String,
        onProgress: (WatchInstallProgress) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val cleanHost = pairingHost.trim()
        val cleanCode = pairingCode.trim().filter { it.isDigit() }
        if (!isPrivateLanHost(cleanHost)) {
            return@withContext Result.failure(IllegalArgumentException("僅允許連線區域網路（Wi-Fi 內網）手錶 IP"))
        }
        if (pairingPort !in 1..65535) {
            return@withContext Result.failure(IllegalArgumentException("配對埠號不正確"))
        }
        if (cleanCode.length != 6) {
            return@withContext Result.failure(IllegalArgumentException("請輸入手錶顯示的 6 位數配對碼"))
        }

        val manager = WatchAdbConnectionManager(context)
        try {
            onProgress(WatchInstallProgress("正在與手錶 $cleanHost:$pairingPort 進行安全配對…", 0.15f))
            val ok = manager.pair(cleanHost, pairingPort, cleanCode)
            if (ok) {
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException("配對未通過，請確認 6 位數配對碼與配對埠是否仍有效"))
            }
        } catch (t: Throwable) {
            Log.w(TAG, "ADB pair failed", t)
            Result.failure(IllegalStateException(humanizeError(t, isPairing = true)))
        } finally {
            runCatching { manager.close() }
        }
    }

    suspend fun installEmbeddedApk(
        context: Context,
        connectHost: String,
        connectPort: Int,
        onProgress: (WatchInstallProgress) -> Unit
    ): WatchAdbInstallOutcome = withContext(Dispatchers.IO) {
        val cleanHost = connectHost.trim()
        if (!isPrivateLanHost(cleanHost)) {
            return@withContext WatchAdbInstallOutcome.Failed("僅允許連線區域網路（Wi-Fi 內網）手錶 IP")
        }
        if (connectPort !in 1..65535) {
            return@withContext WatchAdbInstallOutcome.Failed("連線埠號不正確")
        }

        val apkBytes = runCatching {
            context.assets.open(WatchApkExporter.ASSET_FILE_NAME).use { it.readBytes() }
        }.getOrElse { e ->
            return@withContext WatchAdbInstallOutcome.Failed("讀取內嵌手錶 APK 失敗：${e.message}")
        }

        val manager = WatchAdbConnectionManager(context)
        try {
            onProgress(WatchInstallProgress("正在連線手錶 $cleanHost:$connectPort…", 0.10f))
            val connected = try {
                manager.connect(cleanHost, connectPort)
            } catch (e: AdbPairingRequiredException) {
                return@withContext WatchAdbInstallOutcome.PairingRequired("此手機尚未與手錶配對無線偵錯")
            } catch (e: AdbAuthenticationFailedException) {
                return@withContext WatchAdbInstallOutcome.PairingRequired("手錶尚未信任此手機，請先配對一次")
            } catch (e: SSLException) {
                return@withContext WatchAdbInstallOutcome.PairingRequired("手錶拒絕未配對的 TLS 連線，請先完成首次配對")
            }

            if (!connected) {
                return@withContext WatchAdbInstallOutcome.PairingRequired("尚未授權連線，請先完成首次配對或於手錶點「允許」")
            }

            // 取得手錶型號作為提示（失敗不影響安裝）
            val model = runCatching {
                runShellCommand(manager, "getprop ro.product.model").trim().takeIf { it.isNotBlank() }
            }.getOrNull()

            onProgress(
                WatchInstallProgress(
                    message = if (model != null) "已連線 $model，正在傳送手錶版 APK…" else "已連線手錶，正在傳送手錶版 APK…",
                    fraction = 0.20f
                )
            )

            pushBytesViaSync(manager, apkBytes, REMOTE_TMP_APK) { ratio ->
                val pct = (ratio * 100f).toInt().coerceIn(0, 100)
                onProgress(
                    WatchInstallProgress(
                        message = "正在傳送手錶版 APK（$pct%）…",
                        fraction = 0.20f + ratio * 0.55f
                    )
                )
            }

            onProgress(WatchInstallProgress("傳送完成，手錶正在安裝 WatchLineFix…", 0.82f))
            val installCmd = "pm install -r $REMOTE_TMP_APK; rc=\$?; rm -f $REMOTE_TMP_APK; echo WATCHLINEFIX_EXIT:\$rc"
            val output = runShellCommand(manager, installCmd)
            Log.i(TAG, "Watch pm install output: $output")

            val succeeded = output.contains("Success", ignoreCase = true) ||
                output.contains("WATCHLINEFIX_EXIT:0")
            if (!succeeded) {
                val detail = output.lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("WATCHLINEFIX_EXIT:") }
                    .joinToString(" ")
                    .ifBlank { "未知安裝錯誤" }
                return@withContext WatchAdbInstallOutcome.Failed("手錶安裝失敗：$detail")
            }

            onProgress(WatchInstallProgress("安裝成功！正在自動開啟手錶端 WatchLineFix…", 0.95f))
            runCatching {
                runShellCommand(manager, "am start -n com.watchlinefix/.wear.WatchHomeActivity")
            }

            onProgress(WatchInstallProgress("手錶端安裝完成！", 1f))
            WatchAdbInstallOutcome.Success(deviceModel = model)
        } catch (t: Throwable) {
            Log.w(TAG, "Watch ADB install error", t)
            if (looksLikeUnpairedError(t)) {
                WatchAdbInstallOutcome.PairingRequired("此手機尚未與手錶配對無線偵錯，請先輸入一次 6 位數配對碼")
            } else {
                WatchAdbInstallOutcome.Failed(humanizeError(t, isPairing = false))
            }
        } finally {
            runCatching { manager.disconnect() }
            runCatching { manager.close() }
        }
    }

    suspend fun pairAndInstall(
        context: Context,
        pairingHost: String,
        pairingPort: Int,
        pairingCode: String,
        resolveConnectEndpoint: () -> Pair<String, Int>?,
        onProgress: (WatchInstallProgress) -> Unit
    ): WatchAdbInstallOutcome {
        val pairResult = pairOnly(context, pairingHost, pairingPort, pairingCode, onProgress)
        if (pairResult.isFailure) {
            return WatchAdbInstallOutcome.Failed(pairResult.exceptionOrNull()?.message ?: "配對失敗")
        }

        onProgress(WatchInstallProgress("配對成功！正在尋找手錶無線偵錯連線埠…", 0.18f))
        var target: Pair<String, Int>? = null
        repeat(20) {
            target = resolveConnectEndpoint()
            if (target != null) return@repeat
            delay(250L)
        }

        val (connectHost, connectPort) = target
            ?: return WatchAdbInstallOutcome.Failed("配對已成功！請在手錶回到「無線偵錯」主頁讓系統重新偵測連線埠，再點一次「一鍵安裝手錶版」即可。")

        return installEmbeddedApk(context, connectHost, connectPort, onProgress)
    }

    private fun pushBytesViaSync(
        manager: WatchAdbConnectionManager,
        data: ByteArray,
        remotePath: String,
        onRatio: (Float) -> Unit
    ) {
        val stream = manager.openStream(LocalServices.SYNC)
        stream.use { s ->
            val out = s.openOutputStream()
            val input = s.openInputStream()

            // 1. SEND header: "SEND" + LE uint32(len) + "<path>,33188" (0100644 regular file)
            val pathSpec = "$remotePath,33188".toByteArray(Charsets.UTF_8)
            writeSyncPacketHeader(out, "SEND", pathSpec.size)
            out.write(pathSpec)
            out.flush()

            // 2. DATA chunks
            var offset = 0
            val total = data.size.coerceAtLeast(1)
            while (offset < data.size) {
                val chunkLen = minOf(SYNC_CHUNK_BYTES, data.size - offset)
                writeSyncPacketHeader(out, "DATA", chunkLen)
                out.write(data, offset, chunkLen)
                offset += chunkLen
                onRatio(offset.toFloat() / total.toFloat())
            }

            // 3. DONE + mtime seconds
            val mtimeSec = (System.currentTimeMillis() / 1000L).toInt()
            writeSyncPacketHeader(out, "DONE", mtimeSec)
            out.flush()

            // 4. Read 8-byte response: "OKAY" or "FAIL" + LE uint32(msgLen)
            val resp = readExactly(input, 8)
            val status = String(resp, 0, 4, Charsets.US_ASCII)
            val arg = ByteBuffer.wrap(resp, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (status == "FAIL") {
                val msg = if (arg in 1..4096) {
                    String(readExactly(input, arg), Charsets.UTF_8)
                } else {
                    "sync FAIL"
                }
                error("檔案傳送至手錶失敗：$msg")
            }
            if (status != "OKAY") {
                error("手錶回傳非預期 sync 狀態：$status")
            }

            runCatching {
                writeSyncPacketHeader(out, "QUIT", 0)
                out.flush()
            }
        }
    }

    private fun writeSyncPacketHeader(out: OutputStream, id: String, value: Int) {
        val header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        header.put(id.toByteArray(Charsets.US_ASCII), 0, 4)
        header.putInt(value)
        out.write(header.array())
    }

    private fun readExactly(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(buf, read, count - read)
            if (n < 0) error("手錶連線提早中斷")
            read += n
        }
        return buf
    }

    private fun runShellCommand(manager: WatchAdbConnectionManager, command: String): String {
        val stream = manager.openStream("shell:$command")
        stream.use { s ->
            val input = s.openInputStream()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) out.write(buf, 0, n)
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }

    private fun looksLikeUnpairedError(t: Throwable): Boolean {
        val msg = (t.message ?: "") + " " + (t.cause?.message ?: "")
        return msg.contains("CERTIFICATE", ignoreCase = true) ||
            msg.contains("handshake", ignoreCase = true) ||
            msg.contains("reset by peer", ignoreCase = true) ||
            msg.contains("unauthor", ignoreCase = true) ||
            msg.contains("pairing", ignoreCase = true)
    }

    private fun humanizeError(t: Throwable, isPairing: Boolean): String {
        val raw = t.message.orEmpty()
        return when {
            raw.contains("ECONNREFUSED", ignoreCase = true) || raw.contains("refused", ignoreCase = true) ->
                if (isPairing) {
                    "無法連上配對埠：請確認手錶仍停留在「使用配對碼配對裝置」畫面（關閉該畫面埠號會失效）"
                } else {
                    "手錶拒絕連線：請確認手錶「無線偵錯」已開啟且螢幕保持喚醒"
                }
            raw.contains("ETIMEDOUT", ignoreCase = true) || raw.contains("timed out", ignoreCase = true) ->
                "連線逾時：請確認手機與手錶連上「同一個 Wi-Fi」，且手錶 Wi-Fi 未休眠"
            raw.contains("EHOSTUNREACH", ignoreCase = true) || raw.contains("unreachable", ignoreCase = true) ->
                "找不到手錶：請確認手機與手錶已連上同一個 Wi-Fi 網路"
            raw.isNotBlank() -> raw
            else -> if (isPairing) "配對失敗，請重試" else "連線手錶失敗，請重試"
        }
    }
}
