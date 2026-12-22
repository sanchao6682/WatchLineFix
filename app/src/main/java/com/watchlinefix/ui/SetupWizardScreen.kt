package com.watchlinefix.ui

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.watchlinefix.wear.WatchApkExporter
import com.watchlinefix.wear.WatchInstallStatus
import com.watchlinefix.wear.WearBridgeClient

@Composable
fun SetupWizardScreen(
    permissionStatus: PermissionStatus,
    onRefreshStatus: () -> Unit
) {
    val context = LocalContext.current
    var watchStatus by remember { mutableStateOf(WatchInstallStatus()) }
    var showWatchInstaller by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        WearBridgeClient.queryWatchInstallStatus(context) { watchStatus = it }
    }

    val runtimePermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        onRefreshStatus()
    }

    if (showWatchInstaller) {
        WatchInstallerDialog(
            isAlreadyInstalled = watchStatus.installedWatchNames.isNotEmpty(),
            onDismiss = { showWatchInstaller = false },
            onInstallSucceeded = {
                WearBridgeClient.queryWatchInstallStatus(context) { watchStatus = it }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "初次設定檢查清單",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "本單一安裝包已內嵌 Galaxy Watch 手錶端與區網一鍵無線安裝器（免 Wear Installer 2、絕不連外部伺服器），請依序完成下列 5 步：",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        SetupStepCard(
            step = "1",
            title = "開啟「通知存取權」（必要）",
            description = "讓 WatchLineFix 讀取 LINE 來電的聯絡人姓名與頭像並即時推送給手錶。",
            done = permissionStatus.notificationListener,
            buttonText = if (permissionStatus.notificationListener) "已開啟（重新檢查）" else "前往開啟",
            onClick = { PermissionHelper.openNotificationListenerSettings(context) }
        )

        val runtimePermsDone = permissionStatus.postNotifications &&
            permissionStatus.readPhoneState &&
            permissionStatus.bluetoothConnect
        SetupStepCard(
            step = "2",
            title = "授予通知、通話狀態與藍牙權限（必要）",
            description = "用於同步掛斷狀態、偵測外接藍牙耳機並支援通話中切換手機或耳機音訊。",
            done = runtimePermsDone,
            buttonText = if (runtimePermsDone) "已授權" else "一鍵授權",
            onClick = {
                val perms = buildList {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    add(Manifest.permission.READ_PHONE_STATE)
                    add(Manifest.permission.BLUETOOTH_CONNECT)
                    add(Manifest.permission.READ_CONTACTS)
                    add(Manifest.permission.ANSWER_PHONE_CALLS)
                }.toTypedArray()
                runtimePermLauncher.launch(perms)
            }
        )

        SetupStepCard(
            step = "3",
            title = "電池設為「未受限制」（強烈建議）",
            description = "避免三星深度休眠（Freecess）在待機或通話中凍結 App，可大幅加快手錶顯示速度並確保掛斷即時同步。",
            done = permissionStatus.ignoringBatteryOptimizations,
            buttonText = if (permissionStatus.ignoringBatteryOptimizations) "已設為未受限制" else "開啟電池設定",
            onClick = { PermissionHelper.openBatteryOptimizationSettings(context) }
        )

        SetupStepCard(
            step = "4",
            title = "顯示在其他應用程式上層（建議，切回手機喚起 LINE 用）",
            description = "開啟後，從手錶點「切回手機」時可在背景直接喚起手機上的 LINE 通話畫面切換聽筒／擴音／耳機。",
            done = permissionStatus.overlayPermission,
            buttonText = if (permissionStatus.overlayPermission) "已允許" else "前往開啟",
            onClick = { PermissionHelper.openOverlaySettings(context) }
        )

        // Step 5: 內嵌手錶 APK 一鍵安裝 + Galaxy Wearable & LINE 檢查
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "5. 安裝內嵌手錶端與搭配設定",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    if (watchStatus.installedWatchNames.isNotEmpty()) {
                        Text(
                            text = "✓ 手錶已裝",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "• 點下方「一鍵無線安裝手錶端」會自動偵測同 Wi-Fi 的手錶並直接推送安裝（免 Wear Installer 2）；裝好後會自動開啟手錶畫面，點一下授予權限即可\n" +
                        "• Galaxy Wearable → 手錶設定 → 通知 → 應用程式通知：保持開啟「電話」（確保手錶原生藍牙喇叭與麥克風全通）\n" +
                        "• 若手機端沒有跳出 LINE 來電畫面：請確認 LINE「通知類別 → 來電」開啟「顯示為彈出視窗」，且特殊存取「全螢幕通知」已開啟 LINE",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(modifier = Modifier.height(10.dp))
                if (WatchApkExporter.hasEmbeddedWatchApk(context)) {
                    Button(
                        onClick = { showWatchInstaller = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            if (watchStatus.installedWatchNames.isNotEmpty()) {
                                "一鍵無線更新手錶端（內建免第三方 App）"
                            } else {
                                "一鍵無線安裝手錶端（內建免第三方 App）"
                            }
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val opened = PermissionHelper.openGalaxyWearable(context)
                            if (!opened) {
                                Toast.makeText(context, "找不到 Galaxy Wearable App", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Galaxy Wearable")
                    }
                    OutlinedButton(
                        onClick = { PermissionHelper.openLineNotificationSettings(context) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("檢查 LINE 通知")
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupStepCard(
    step: String,
    title: String,
    description: String,
    done: Boolean,
    buttonText: String,
    onClick: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "$step. $title",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (done) "✓ 完成" else "待設定",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            if (done) {
                OutlinedButton(onClick = onClick) {
                    Text(buttonText)
                }
            } else {
                Button(onClick = onClick) {
                    Text(buttonText)
                }
            }
        }
    }
}
