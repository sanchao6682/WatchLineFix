package com.watchlinefix.ui

import android.widget.Toast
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.watchlinefix.bridge.ActiveCallStatus
import com.watchlinefix.bridge.CallStateMachine
import com.watchlinefix.bridge.WatchAudioRouter
import com.watchlinefix.bridge.WatchNotificationBridge
import com.watchlinefix.config.AppPreferences
import com.watchlinefix.wear.WatchApkExporter
import com.watchlinefix.wear.WatchInstallLaunchResult
import com.watchlinefix.wear.WatchInstallStatus
import com.watchlinefix.wear.WearBridgeClient

@Composable
fun DashboardScreen(
    permissionStatus: PermissionStatus,
    onJumpToSetup: () -> Unit
) {
    val context = LocalContext.current
    val settings by AppPreferences.settings.collectAsState()
    val listenerConnected by CallStateMachine.listenerConnected.collectAsState()
    val callStatus by CallStateMachine.status.collectAsState()
    var watchStatus by remember { mutableStateOf(WatchInstallStatus()) }
    var audioSummary by remember { mutableStateOf(WatchAudioRouter.getAudioRouteSummary(context)) }
    var exportedFileForDialog by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        WearBridgeClient.queryWatchInstallStatus(context) { watchStatus = it }
        audioSummary = WatchAudioRouter.getAudioRouteSummary(context)
    }

    val triggerWatchInstall = {
        when (val res = WatchApkExporter.exportToDownloadsAndLaunch(context)) {
            is WatchInstallLaunchResult.OpenedInstaller -> {
                Toast.makeText(
                    context,
                    "已匯出 ${res.savedFileName} 至「下載」，正在開啟 ${res.appName}",
                    Toast.LENGTH_LONG
                ).show()
            }
            is WatchInstallLaunchResult.NeedInstallerTool -> {
                exportedFileForDialog = res.savedFileName
            }
            is WatchInstallLaunchResult.Failed -> {
                Toast.makeText(context, res.reason, Toast.LENGTH_LONG).show()
            }
        }
    }

    exportedFileForDialog?.let { fileName ->
        AlertDialog(
            onDismissRequest = { exportedFileForDialog = null },
            title = { Text("已匯出手錶端 APK") },
            text = {
                Text(
                    "已將手錶端安裝檔「$fileName」儲存到手機的「下載（Downloads）」資料夾。\n\n" +
                        "由於 Wear OS 系統限制無法直接由藍牙靜默安裝，建議前往 Play 商店安裝免費的「Wear Installer 2」，開啟即可一鍵推送至 Galaxy Watch；或點「分享檔案」改用電腦 ADB 傳送。"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        exportedFileForDialog = null
                        WatchApkExporter.openWearInstallerInPlayStore(context)
                    }
                ) {
                    Text("下載 Wear Installer 2")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = {
                            exportedFileForDialog = null
                            WatchApkExporter.shareEmbeddedWatchApk(context)
                        }
                    ) {
                        Text("分享檔案")
                    }
                    TextButton(onClick = { exportedFileForDialog = null }) {
                        Text("關閉")
                    }
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. 服務狀態卡片
        val ready = permissionStatus.notificationListener && permissionStatus.postNotifications
        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (ready && settings.enabled) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.errorContainer
                }
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (ready && settings.enabled) "守護中（100% 離線運作）" else "尚未完成必要權限或已暫停",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = buildString {
                                append("監聽服務：")
                                append(if (listenerConnected) "已連線" else if (permissionStatus.notificationListener) "等待系統綁定" else "未授權")
                                append(" ｜ 狀態：")
                                append(formatCallStatus(callStatus))
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Switch(
                        checked = settings.enabled,
                        onCheckedChange = { checked ->
                            AppPreferences.update { it.copy(enabled = checked) }
                        }
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = when {
                        watchStatus.installedWatchNames.isNotEmpty() ->
                            "✓ 手錶端 WatchLineFix 已就緒：${watchStatus.installedWatchNames.joinToString("、")}"
                        watchStatus.connectedWatchNames.isNotEmpty() ->
                            "已連線 ${watchStatus.connectedWatchNames.joinToString("、")}，尚未偵測到手錶端 WatchLineFix"
                        else ->
                            "尚未偵測到手錶藍牙連線（請確認 Galaxy Watch 已與手機連線）"
                    },
                    style = MaterialTheme.typography.bodySmall
                )

                if (watchStatus.installedWatchNames.isEmpty() && WatchApkExporter.hasEmbeddedWatchApk(context)) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(onClick = triggerWatchInstall) {
                        Text("一鍵匯出手錶 APK 並開啟安裝工具")
                    }
                }

                if (!ready) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(onClick = onJumpToSetup) {
                        Text("前往設定引導完成權限")
                    }
                }
            }
        }

        // 2. 通話音訊位置選擇卡片（手機聽筒 / 擴音 / 外接藍牙耳機 / 開啟 LINE 切換）
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "通話音訊位置",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    TextButton(
                        onClick = {
                            audioSummary = WatchAudioRouter.getAudioRouteSummary(context)
                            WearBridgeClient.queryWatchInstallStatus(context) { watchStatus = it }
                        }
                    ) {
                        Text("重新整理")
                    }
                }

                Text(
                    text = buildString {
                        append("目前通訊音訊：${audioSummary.currentDeviceName}\n")
                        if (audioSummary.hasExternalHeadset) {
                            append("已偵測外接藍牙耳機：${audioSummary.externalHeadsetName}")
                        } else {
                            append("外接藍牙耳機：未連線（連上後可於此或手錶直接切換）")
                        }
                        if (audioSummary.hasWatchConnected) {
                            append("\n已偵測手錶語音：${audioSummary.watchName}")
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            WatchAudioRouter.routeToPhone(context)
                            audioSummary = WatchAudioRouter.getAudioRouteSummary(context)
                            Toast.makeText(context, "已送出切回「手機聽筒」（若 LINE 鎖定手錶音訊請點下方開啟 LINE 切換）", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("手機聽筒")
                    }
                    OutlinedButton(
                        onClick = {
                            WatchAudioRouter.routeToSpeaker(context)
                            audioSummary = WatchAudioRouter.getAudioRouteSummary(context)
                            Toast.makeText(context, "已送出切換至「手機擴音」", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("手機擴音")
                    }
                }

                if (audioSummary.hasExternalHeadset) {
                    Button(
                        onClick = {
                            val (_, name) = WatchAudioRouter.routeToHeadset(context)
                            audioSummary = WatchAudioRouter.getAudioRouteSummary(context)
                            Toast.makeText(
                                context,
                                "已送出切換至藍牙耳機：${name ?: audioSummary.externalHeadsetName}",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("切換至耳機：${audioSummary.externalHeadsetName}")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val opened = WatchAudioRouter.openActiveCallAudioUi(context)
                            if (!opened) {
                                Toast.makeText(context, "目前無進行中的 LINE 通話可喚起", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("開啟 LINE 切音訊")
                    }
                    OutlinedButton(
                        onClick = { PermissionHelper.openBluetoothAudioSettings(context) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("系統藍牙設定")
                    }
                }

                Text(
                    text = "提示：Android 15/16 會將進行中的 LINE 語音通道鎖定於 LINE 本身與手錶原廠 HFP；若直接點上方按鈕音訊仍留在手錶，點「開啟 LINE 切音訊」即可一鍵選手機／擴音／耳機。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 3. 核心功能開關
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "手錶來電設定",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                ToggleRow(
                    title = "手錶全螢幕 LINE 來電介面（推薦）",
                    subtitle = "顯示正確聯絡人姓名與頭像，左綠接聽／右紅拒接，並支援通話中切手機或外接藍牙耳機。",
                    checked = settings.useWearCompanionApp,
                    onCheckedChange = { v -> AppPreferences.update { it.copy(useWearCompanionApp = v) } }
                )

                HorizontalDivider()

                Text(
                    text = "選用相容設定（僅關閉原廠「電話」通知時才需開啟）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                ToggleRow(
                    title = "同時橋接一般行動電話與未接來電",
                    subtitle = "保持 Galaxy Wearable「電話」開啟時建議關閉此項，可避免重複通知並更省電。",
                    checked = settings.bridgeCellularCalls,
                    onCheckedChange = { v ->
                        AppPreferences.update {
                            it.copy(
                                bridgeCellularCalls = v,
                                bridgeMissedCellularCalls = v
                            )
                        }
                    }
                )

                ToggleRow(
                    title = "純手機模式 LINE 強化通知（未裝手錶端時用）",
                    subtitle = "若未安裝手錶端 APK，可開啟此項改以通知卡片方式推送 LINE 來電。",
                    checked = settings.enhanceLineNotifications,
                    onCheckedChange = { v -> AppPreferences.update { it.copy(enhanceLineNotifications = v) } }
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            WearBridgeClient.sendPreviewCallToWatch(context)
                            Toast.makeText(context, "已推送全螢幕模擬來電至手錶", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("手錶預覽來電")
                    }
                    OutlinedButton(
                        onClick = {
                            WatchNotificationBridge.sendWatchSyncTestNotification(context)
                            Toast.makeText(context, "已發送測試通知，請檢查 Galaxy Watch", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("測試通知同步")
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun formatCallStatus(status: ActiveCallStatus): String = when (status) {
    ActiveCallStatus.Idle -> "待機"
    is ActiveCallStatus.LineRinging -> "LINE 響鈴（${status.callerName}）"
    is ActiveCallStatus.LineOngoing -> "LINE 通話中（${status.callerName}）"
    is ActiveCallStatus.CellularRinging -> "電信響鈴（${status.callerDisplay}）"
    is ActiveCallStatus.CellularOngoing -> "電信通話中（${status.callerDisplay}）"
}
