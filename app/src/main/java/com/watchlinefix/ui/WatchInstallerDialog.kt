package com.watchlinefix.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.watchlinefix.BuildConfig
import com.watchlinefix.wear.WatchAdbInstallOutcome
import com.watchlinefix.wear.WatchAdbInstaller
import com.watchlinefix.wear.WatchApkExporter
import com.watchlinefix.wear.WatchInstallProgress
import com.watchlinefix.wear.WatchMdnsScanner
import kotlinx.coroutines.launch

@Composable
fun WatchInstallerDialog(
    isAlreadyInstalled: Boolean,
    onDismiss: () -> Unit,
    onInstallSucceeded: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scanner = remember(context) { WatchMdnsScanner(context) }
    val mdnsState by scanner.state.collectAsState()

    var selectedConnectHostPort by remember { mutableStateOf("") }
    var manualConnectInput by remember { mutableStateOf("") }
    var showPairingSection by remember { mutableStateOf(false) }
    var manualPairingInput by remember { mutableStateOf("") }
    var pairingCode by remember { mutableStateOf("") }
    var showManualFallback by remember { mutableStateOf(false) }

    var isBusy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<WatchInstallProgress?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var installDone by remember { mutableStateOf(false) }

    DisposableEffect(scanner) {
        scanner.start()
        onDispose { scanner.stop() }
    }

    // 自動套用最新偵測到的手錶連線埠
    LaunchedEffect(mdnsState.connectEndpoints) {
        val primary = mdnsState.primaryConnect
        if (primary != null && (selectedConnectHostPort.isBlank() ||
                mdnsState.connectEndpoints.none { it.hostPort == selectedConnectHostPort })
        ) {
            selectedConnectHostPort = primary.hostPort
        }
    }

    // 當手錶打開「使用配對碼配對裝置」畫面時，自動展開配對輸入欄
    LaunchedEffect(mdnsState.primaryPairing) {
        if (mdnsState.primaryPairing != null) {
            showPairingSection = true
        }
    }

    val effectiveConnectTarget: Pair<String, Int>? = remember(
        selectedConnectHostPort,
        manualConnectInput,
        mdnsState.primaryConnect
    ) {
        WatchAdbInstaller.parseHostPort(manualConnectInput)
            ?: WatchAdbInstaller.parseHostPort(selectedConnectHostPort)
            ?: mdnsState.primaryConnect?.let { it.host to it.port }
    }

    val effectivePairingTarget: Pair<String, Int>? = remember(
        manualPairingInput,
        mdnsState.primaryPairing
    ) {
        WatchAdbInstaller.parseHostPort(manualPairingInput)
            ?: mdnsState.primaryPairing?.let { it.host to it.port }
    }

    fun handleOutcome(outcome: WatchAdbInstallOutcome) {
        when (outcome) {
            is WatchAdbInstallOutcome.Success -> {
                installDone = true
                isError = false
                val modelHint = outcome.deviceModel?.let { "（$it）" }.orEmpty()
                statusMessage = "✓ 手錶端 v${BuildConfig.VERSION_NAME} 安裝完成$modelHint！已在手錶自動開啟 WatchLineFix，請在手錶上點一下授予權限即可。"
                onInstallSucceeded()
            }
            is WatchAdbInstallOutcome.PairingRequired -> {
                showPairingSection = true
                isError = false
                statusMessage = "${outcome.reason}。\n請在手錶「無線偵錯」點「使用配對碼配對裝置」，輸入下方 6 位數配對碼後按「配對並安裝」。"
            }
            is WatchAdbInstallOutcome.Failed -> {
                isError = true
                statusMessage = outcome.reason
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = {
            Text(
                text = if (isAlreadyInstalled) {
                    "一鍵更新手錶端（v${BuildConfig.VERSION_NAME}）"
                } else {
                    "一鍵安裝手錶端（v${BuildConfig.VERSION_NAME}）"
                },
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "內建區網無線安裝（免 Wear Installer 2，僅連同 Wi-Fi 手錶）：\n" +
                        "1. 手機與 Galaxy Watch 連上「同一個 Wi-Fi」\n" +
                        "2. 手錶開啟：設定 → 開發人員選項 → 無線偵錯\n" +
                        "（首次開啟開發人員選項：設定 → 關於手錶 → 軟體資訊 → 連點「軟體版本」5 次）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // 自動偵測手錶狀態卡片
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (effectiveConnectTarget != null) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                if (effectiveConnectTarget == null && mdnsState.isScanning) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                }
                                Text(
                                    text = if (effectiveConnectTarget != null) {
                                        "✓ 已偵測手錶：${effectiveConnectTarget.first}:${effectiveConnectTarget.second}"
                                    } else {
                                        "正在自動搜尋同 Wi-Fi 手錶…"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            TextButton(
                                enabled = !isBusy,
                                onClick = { scanner.restart() }
                            ) {
                                Text("重掃")
                            }
                        }

                        if (mdnsState.connectEndpoints.size > 1) {
                            Text(
                                text = "偵測到多個裝置，請點選你的手錶：",
                                style = MaterialTheme.typography.labelSmall
                            )
                            mdnsState.connectEndpoints.forEach { ep ->
                                val picked = ep.hostPort == selectedConnectHostPort
                                OutlinedButton(
                                    enabled = !isBusy,
                                    onClick = {
                                        selectedConnectHostPort = ep.hostPort
                                        manualConnectInput = ""
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(if (picked) "✓ ${ep.hostPort}" else ep.hostPort)
                                }
                            }
                        }
                    }
                }

                // 主按鈕：已配對直接一鍵安裝／更新；未配對會自動引導至下方配對欄
                Button(
                    enabled = !isBusy && effectiveConnectTarget != null,
                    onClick = {
                        val target = effectiveConnectTarget ?: return@Button
                        isBusy = true
                        isError = false
                        installDone = false
                        statusMessage = null
                        progress = WatchInstallProgress("正在連線手錶…", 0.08f)
                        scope.launch {
                            val outcome = WatchAdbInstaller.installEmbeddedApk(
                                context = context,
                                connectHost = target.first,
                                connectPort = target.second,
                                onProgress = { p -> progress = p }
                            )
                            isBusy = false
                            handleOutcome(outcome)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (isBusy) "安裝進行中…"
                        else if (isAlreadyInstalled) "一鍵更新手錶版"
                        else "一鍵安裝手錶版"
                    )
                }

                // 進度條與狀態回報
                if (isBusy || progress != null) {
                    progress?.let { p ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (p.fraction != null) {
                                LinearProgressIndicator(
                                    progress = { p.fraction.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            Text(
                                text = p.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                statusMessage?.let { msg ->
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = when {
                                installDone -> MaterialTheme.colorScheme.primaryContainer
                                isError -> MaterialTheme.colorScheme.errorContainer
                                else -> MaterialTheme.colorScheme.secondaryContainer
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                // 首次配對區塊（自動偵測配對埠，使用者只要輸入 6 位數配對碼）
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "首次安裝需配對一次",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    TextButton(
                        enabled = !isBusy,
                        onClick = { showPairingSection = !showPairingSection }
                    ) {
                        Text(if (showPairingSection) "收起" else "展開配對")
                    }
                }

                if (showPairingSection) {
                    Text(
                        text = "在手錶「無線偵錯」點「使用配對碼配對裝置」並保持畫面開啟，這裡會自動抓到配對埠；只需輸入 6 位數配對碼即可（配對一次後，之後更新免再輸入）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Text(
                        text = if (mdnsState.primaryPairing != null) {
                            "✓ 已自動偵測配對埠：${mdnsState.primaryPairing!!.hostPort}（免手動填寫）"
                        } else {
                            "等待偵測配對埠…（請在手錶點「使用配對碼配對裝置」）"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (mdnsState.primaryPairing != null) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )

                    OutlinedTextField(
                        value = pairingCode,
                        onValueChange = { input ->
                            pairingCode = input.filter { it.isDigit() }.take(6)
                        },
                        enabled = !isBusy,
                        singleLine = true,
                        label = { Text("6 位數配對碼") },
                        placeholder = { Text("例如 642431") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (mdnsState.primaryPairing == null) {
                        OutlinedTextField(
                            value = manualPairingInput,
                            onValueChange = { manualPairingInput = it },
                            enabled = !isBusy,
                            singleLine = true,
                            label = { Text("手動配對 IP:埠（未自動偵測到時才填）") },
                            placeholder = { Text("例如 192.168.1.118:41453") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Button(
                        enabled = !isBusy && effectivePairingTarget != null && pairingCode.length == 6,
                        onClick = {
                            val pairTarget = effectivePairingTarget ?: return@Button
                            isBusy = true
                            isError = false
                            installDone = false
                            statusMessage = null
                            progress = WatchInstallProgress("正在與手錶安全配對…", 0.10f)
                            scope.launch {
                                val outcome = WatchAdbInstaller.pairAndInstall(
                                    context = context,
                                    pairingHost = pairTarget.first,
                                    pairingPort = pairTarget.second,
                                    pairingCode = pairingCode,
                                    resolveConnectEndpoint = {
                                        WatchAdbInstaller.parseHostPort(manualConnectInput)
                                            ?: scanner.state.value.primaryConnect?.let { it.host to it.port }
                                            ?: WatchAdbInstaller.parseHostPort(selectedConnectHostPort)
                                    },
                                    onProgress = { p -> progress = p }
                                )
                                isBusy = false
                                if (outcome is WatchAdbInstallOutcome.Success) {
                                    pairingCode = ""
                                }
                                handleOutcome(outcome)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("配對並自動安裝手錶版")
                    }
                }

                // 進階備用區：手動連線 IP:Port 與匯出／分享 APK
                TextButton(
                    enabled = !isBusy,
                    onClick = { showManualFallback = !showManualFallback }
                ) {
                    Text(if (showManualFallback) "隱藏手動 IP 與備用匯出" else "沒偵測到手錶？手動填 IP 或匯出 APK")
                }

                if (showManualFallback) {
                    OutlinedTextField(
                        value = manualConnectInput,
                        onValueChange = { manualConnectInput = it },
                        enabled = !isBusy,
                        singleLine = true,
                        label = { Text("手動無線偵錯 IP:埠") },
                        placeholder = { Text("例如 192.168.1.118:44547") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            enabled = !isBusy,
                            onClick = {
                                val res = WatchApkExporter.exportToDownloads(context)
                                Toast.makeText(
                                    context,
                                    res.fold(
                                        onSuccess = { "已匯出至下載：$it" },
                                        onFailure = { "匯出失敗：${it.message}" }
                                    ),
                                    Toast.LENGTH_LONG
                                ).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("匯出至下載")
                        }
                        OutlinedButton(
                            enabled = !isBusy,
                            onClick = { WatchApkExporter.shareEmbeddedWatchApk(context) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("分享 APK")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isBusy,
                onClick = onDismiss
            ) {
                Text(if (installDone) "完成" else "關閉")
            }
        }
    )
}
