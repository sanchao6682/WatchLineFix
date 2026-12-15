package com.watchlinefix.wear

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

class WatchHomeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WearCallListenerService.ensureChannel(this)

        if (jumpToActiveCallIfNeeded()) {
            finish()
            return
        }

        setContent {
            WatchHomeScreen(
                onPreviewIncoming = {
                    WatchCallState.onIncoming(
                        token = "preview_${System.currentTimeMillis()}",
                        origin = "LINE",
                        callerName = "王小明",
                        subtitle = "LINE 語音來電",
                        isVideo = false,
                        canAccept = true,
                        canDecline = true
                    )
                    startActivity(Intent(this, IncomingCallActivity::class.java))
                }
            )
        }
    }

    override fun onResume() {
        super.onResume()
        jumpToActiveCallIfNeeded()
    }

    private fun jumpToActiveCallIfNeeded(): Boolean {
        if (WatchCallState.state.value is WatchCallUiState.Idle) return false
        WatchCallState.clearUserDismissed()
        startActivity(
            Intent(this, IncomingCallActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                putExtra(IncomingCallActivity.EXTRA_RETURN_TO_CALL, true)
            }
        )
        return true
    }
}

@Composable
private fun WatchHomeScreen(onPreviewIncoming: () -> Unit) {
    val context = LocalContext.current
    val lastPongMs by WatchCallState.lastPongMs.collectAsState()

    var hasNotifPerm by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
        )
    }
    var hasCallPerms by remember {
        mutableStateOf(WatchTelecomHelper.hasCallPermissions(context))
    }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasNotifPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        hasCallPerms = WatchTelecomHelper.hasCallPermissions(context)
    }

    LaunchedEffect(Unit) {
        WatchPhoneSender.sendPing(context)
    }

    val connected = lastPongMs > 0L
    val allPermsReady = hasNotifPerm && hasCallPerms

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "WatchLineFix",
            color = Color(0xFF06C755),
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = if (connected) "✓ 已連線手機端" else "尚未收到手機回應",
            color = if (connected) Color(0xFF4CE08A) else Color(0xFFFFB74D),
            fontSize = 12.sp,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(2.dp))

        if (!allPermsReady) {
            Button(
                onClick = {
                    val perms = buildList {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        add(Manifest.permission.ANSWER_PHONE_CALLS)
                        add(Manifest.permission.READ_PHONE_STATE)
                    }.toTypedArray()
                    permLauncher.launch(perms)
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1A73E8)),
                shape = RoundedCornerShape(24.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("授予手錶接聽與通知權限", fontSize = 11.sp)
            }
        }

        Button(
            onClick = onPreviewIncoming,
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF06C755)),
            shape = RoundedCornerShape(24.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("預覽來電畫面", fontSize = 12.sp, color = Color.Black, fontWeight = FontWeight.Bold)
        }

        OutlinedButton(
            onClick = { WatchPhoneSender.sendPing(context) },
            shape = RoundedCornerShape(24.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("測試手機連線", fontSize = 12.sp, color = Color.White)
        }

        Text(
            text = "左綠接聽 · 右紅拒接\n100% 離線藍牙同步",
            color = Color(0xFF8E97A4),
            fontSize = 10.sp,
            textAlign = TextAlign.Center
        )
    }
}
