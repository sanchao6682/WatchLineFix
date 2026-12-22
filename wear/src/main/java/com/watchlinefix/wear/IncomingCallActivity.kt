package com.watchlinefix.wear

import android.app.ActivityManager
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * 原廠風格圓形全螢幕來電畫面：
 * - 上方：通話來源標籤 + 圓形聯絡人頭像 + 大字姓名
 * - 下方左右並排：左邊綠色「接聽」圓鈕、右邊紅色「拒接」圓鈕（免滑動一鍵操作）
 */
class IncomingCallActivity : ComponentActivity() {

    private var vibrator: Vibrator? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var userInteracted = false
    private var userDismissed = false
    private var wasScreenOffOnPause = false
    private val oledSleepBlackoutState = mutableStateOf(false)
    private var lastReclaimedToken: String? = null
    private var lastPhaseTag: String? = null
    private var reclaimCount = 0
    private var phaseStartedAtMs = 0L

    private val reclaimRunnable = Runnable {
        if (isActivityResumed || isFinishing || isDestroyed || userDismissed) return@Runnable
        if (WatchCallState.isUserDismissed()) return@Runnable
        val pm = getSystemService(PowerManager::class.java)
        if (pm != null && !pm.isInteractive) return@Runnable
        val cur = WatchCallState.state.value
        val shouldReclaim = when (cur) {
            is WatchCallUiState.Ringing -> !userInteracted
            is WatchCallUiState.Answering -> true
            is WatchCallUiState.Ongoing -> cur.answeredOnWatch
            WatchCallUiState.Idle -> false
        }
        if (!shouldReclaim || reclaimCount >= MAX_RECLAIM_PER_PHASE) return@Runnable
        reclaimCount++

        runCatching {
            val am = getSystemService(ActivityManager::class.java)
            am?.moveTaskToFront(taskId, 0)
        }
        val intent = Intent(this, IncomingCallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        }
        runCatching { startActivity(intent) }

        // 同步透過 FullScreenIntent 通知請手錶 SystemUI (BAL_ALLOW_ALLOWLISTED_UID) 強制拉回最上層，
        // 避免三星原廠「未知」InCallActivity 搶佔焦點後一般 startActivity 被 BAL 擋住
        val (caller, subtitle) = when (cur) {
            is WatchCallUiState.Ringing -> cur.callerName to cur.subtitle
            is WatchCallUiState.Answering -> cur.callerName to "接通中…"
            is WatchCallUiState.Ongoing -> cur.callerName to "通話中"
            WatchCallUiState.Idle -> return@Runnable
        }
        WearCallListenerService.repostFullScreenNotification(this, caller, subtitle)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.getBooleanExtra(EXTRA_RETURN_TO_CALL, false) == true) {
            userDismissed = false
            WatchCallState.clearUserDismissed()
        }
        setShowWhenLocked(true)
        val initialRinging = WatchCallState.state.value is WatchCallUiState.Ringing
        setTurnScreenOn(initialRinging)
        if (initialRinging) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        vibrator = getSystemService(VibratorManager::class.java)?.defaultVibrator

        setContent {
            val uiState by WatchCallState.state.collectAsState()
            val oledSleepBlackout by oledSleepBlackoutState

            LaunchedEffect(uiState) {
                when (val cur = uiState) {
                    is WatchCallUiState.Ringing -> {
                        oledSleepBlackoutState.value = false
                        setScreenBlackout(false)
                        setTurnScreenOn(true)
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        val phase = "ring_${cur.token}"
                        if (lastReclaimedToken != cur.token || lastPhaseTag != phase) {
                            lastReclaimedToken = cur.token
                            lastPhaseTag = phase
                            reclaimCount = 0
                            userInteracted = false
                            userDismissed = false
                            phaseStartedAtMs = System.currentTimeMillis()
                        }
                        startRingingVibration()
                    }
                    is WatchCallUiState.Answering -> {
                        oledSleepBlackoutState.value = false
                        setScreenBlackout(false)
                        val phase = "ans_${cur.token}"
                        if (lastPhaseTag != phase) {
                            lastPhaseTag = phase
                            reclaimCount = 0
                            phaseStartedAtMs = System.currentTimeMillis()
                        }
                        mainHandler.removeCallbacks(reclaimRunnable)
                        stopVibration()
                        WearCallListenerService.cancelIncomingNotification(this@IncomingCallActivity)
                    }
                    is WatchCallUiState.Ongoing -> {
                        // 進入通話中即解除 FLAG_KEEP_SCREEN_ON 與 setTurnScreenOn，讓手錶螢幕能自動關閉省電
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        setTurnScreenOn(false)
                        val phase = "ongoing_${cur.token}"
                        val isNewOngoingPhase = lastPhaseTag != phase
                        if (isNewOngoingPhase) {
                            lastPhaseTag = phase
                            reclaimCount = 0
                            phaseStartedAtMs = System.currentTimeMillis()
                        }
                        mainHandler.removeCallbacks(reclaimRunnable)
                        stopVibration()
                        WearCallListenerService.cancelIncomingNotification(this@IncomingCallActivity)
                        // 若是在「手機端（電話）」接聽，自動將 OLED 畫面轉暗黑休眠直到使用者點擊螢幕喚醒
                        if (!cur.answeredOnWatch && isNewOngoingPhase) {
                            delay(800L)
                            if (WatchCallState.state.value is WatchCallUiState.Ongoing) {
                                oledSleepBlackoutState.value = true
                                setScreenBlackout(true)
                            }
                        }
                    }
                    WatchCallUiState.Idle -> {
                        oledSleepBlackoutState.value = false
                        setScreenBlackout(false)
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        mainHandler.removeCallbacks(reclaimRunnable)
                        stopVibration()
                        WearCallListenerService.cancelAllCallNotifications(this@IncomingCallActivity)
                        finish()
                    }
                }
            }

            // 直接監聽手錶本機藍牙 HFP 通話狀態（以 token 為 key，跨響鈴→通話與頭像更新持續追蹤）：
            // 即使手機端在通話中被三星 Freecess 凍結未送出 /call/ended，只要曾經看過 HFP 活躍，
            // 隨後手機或對方掛斷導致手錶 HFP 結束（isInCall 連續兩次變 false），手錶立即自動關閉通話畫面！
            val activeToken = when (val cur = uiState) {
                is WatchCallUiState.Ringing -> cur.token
                is WatchCallUiState.Answering -> cur.token
                is WatchCallUiState.Ongoing -> cur.token
                WatchCallUiState.Idle -> null
            }
            LaunchedEffect(activeToken) {
                val token = activeToken ?: return@LaunchedEffect
                if (token.startsWith("preview_")) return@LaunchedEffect

                var sawHfpActive = WatchTelecomHelper.isWatchInCall(this@IncomingCallActivity)
                var consecutiveEnded = 0
                while (true) {
                    // 螢幕休眠不在前景時放慢檢查頻率更省電，亮屏時維持 450ms 快速偵測掛斷
                    delay(if (isActivityResumed) 450L else 1_500L)
                    if (WatchCallState.state.value is WatchCallUiState.Idle) break
                    val inCall = WatchTelecomHelper.isWatchInCall(this@IncomingCallActivity)
                    if (inCall) {
                        sawHfpActive = true
                        consecutiveEnded = 0
                    } else if (sawHfpActive) {
                        consecutiveEnded++
                        if (consecutiveEnded >= 2) {
                            WatchCallState.onEnded()
                            break
                        }
                    }
                }
            }

            if (oledSleepBlackout && uiState is WatchCallUiState.Ongoing) {
                // 手機端接聽後 OLED 進入純黑省電休眠（零發光並讓系統自然關閉螢幕），點擊螢幕任何處立即喚醒
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            oledSleepBlackoutState.value = false
                            setScreenBlackout(false)
                        }
                )
            } else {
                WatchCallScreen(
                    state = uiState,
                    onAccept = { token, origin, caller ->
                        userInteracted = true
                        mainHandler.removeCallbacks(reclaimRunnable)
                        stopVibration()
                        WearCallListenerService.cancelIncomingNotification(this@IncomingCallActivity)
                        WatchCallState.onAnswering(token, origin, caller)

                        // 優先透過手錶本機 TelecomManager 發送標準藍牙 HFP 接聽（ATA），讓聲音與麥克風直接走手錶！
                        val answeredViaHfp = !token.startsWith("preview_") &&
                            WatchTelecomHelper.answerViaWatchHfp(this@IncomingCallActivity)
                        if (!answeredViaHfp) {
                            // 若手錶無 HFP 連線或為預覽模式，退回手機端接聽指令
                            WatchPhoneSender.sendAccept(this@IncomingCallActivity, token, origin)
                        }
                    },
                    onDecline = { token, origin ->
                        userInteracted = true
                        userDismissed = true
                        WatchCallState.markUserDismissed(token)
                        mainHandler.removeCallbacks(reclaimRunnable)
                        stopVibration()
                        WearCallListenerService.cancelAllCallNotifications(this@IncomingCallActivity)

                        val endedViaHfp = !token.startsWith("preview_") &&
                            WatchTelecomHelper.endViaWatchHfp(this@IncomingCallActivity)
                        if (!endedViaHfp) {
                            WatchPhoneSender.sendDecline(this@IncomingCallActivity, token, origin)
                        }
                        WatchCallState.onEnded()
                        finish()
                    },
                    onSwitchToPhone = { token ->
                        userInteracted = true
                        userDismissed = true
                        WatchCallState.markUserDismissed(token)
                        mainHandler.removeCallbacks(reclaimRunnable)
                        WearCallListenerService.cancelIncomingNotification(this@IncomingCallActivity)
                        // 1. 通知手機端將音訊切回手機聽筒並喚起 LINE 通話畫面
                        WatchPhoneSender.sendRoutePhoneAudio(this@IncomingCallActivity)
                        // 2. 同時切換到手錶原廠通話面板（若需要也可直接點原廠「在手機上通話」），且不再彈回 WatchLineFix
                        WatchTelecomHelper.showNativeInCallScreen(this@IncomingCallActivity)
                        finish()
                    },
                    onSwitchToHeadset = { headsetName ->
                        val label = headsetName.ifBlank { "藍牙耳機" }
                        WatchCallState.onAudioStatusHint("已切換至 $label")
                        WatchPhoneSender.sendRouteHeadsetAudio(this@IncomingCallActivity)
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_RETURN_TO_CALL, false)) {
            userDismissed = false
            WatchCallState.clearUserDismissed()
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        // 若螢幕剛從休眠關閉中被點擊喚醒，直接解除黑屏休眠還原正常亮度與通話畫面（點一下即喚醒）
        if (wasScreenOffOnPause) {
            wasScreenOffOnPause = false
            oledSleepBlackoutState.value = false
            setScreenBlackout(false)
        }
        // 關鍵：若是 singleTop onNewIntent 造成的短暫 onPause→onResume，立即取消排程，不消耗 reclaimCount
        mainHandler.removeCallbacks(reclaimRunnable)
    }

    override fun onPause() {
        super.onPause()
        isActivityResumed = false
        // 若是使用者往右滑退出或按返回鍵（isFinishing=true），立即標記為使用者主動離開，絕不再彈回 WatchLineFix！
        if (isFinishing || isDestroyed || userDismissed) {
            userDismissed = true
            WatchCallState.markUserDismissed(WatchCallState.currentToken())
            mainHandler.removeCallbacks(reclaimRunnable)
            return
        }
        if (WatchCallState.isUserDismissed()) {
            mainHandler.removeCallbacks(reclaimRunnable)
            return
        }
        // 若螢幕已經自動休眠關閉（isInteractive == false），絕不再拉回喚醒螢幕！
        val pm = getSystemService(PowerManager::class.java)
        if (pm != null && !pm.isInteractive) {
            wasScreenOffOnPause = true
            mainHandler.removeCallbacks(reclaimRunnable)
            return
        }
        val cur = WatchCallState.state.value
        val elapsed = System.currentTimeMillis() - phaseStartedAtMs
        val shouldWatch = when (cur) {
            is WatchCallUiState.Ringing -> !userInteracted && elapsed in 0..8_000L
            is WatchCallUiState.Answering -> elapsed in 0..3_000L
            is WatchCallUiState.Ongoing -> cur.answeredOnWatch && elapsed in 0..3_000L
            WatchCallUiState.Idle -> false
        }
        // 三星原廠「未知」InCallActivity 通常在響鈴後 ~1 秒才搶佔焦點；
        // 偵測到非使用者主動退出的真正失焦後 90ms 內立即拉回最上層
        if (shouldWatch && reclaimCount < MAX_RECLAIM_PER_PHASE) {
            mainHandler.removeCallbacks(reclaimRunnable)
            mainHandler.postDelayed(reclaimRunnable, 90L)
        }
    }

    override fun onDestroy() {
        isActivityResumed = false
        mainHandler.removeCallbacks(reclaimRunnable)
        stopVibration()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_RETURN_TO_CALL = "return_to_call"

        @Volatile
        var isActivityResumed: Boolean = false
            private set

        private const val MAX_RECLAIM_PER_PHASE = 5
    }

    private fun setScreenBlackout(blackout: Boolean) {
        runCatching {
            val lp = window.attributes
            lp.screenBrightness = if (blackout) 0.005f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = lp
        }
    }

    private fun startRingingVibration() {
        val v = vibrator ?: return
        val timings = longArrayOf(0, 500, 300, 500, 900)
        val amplitudes = intArrayOf(0, 220, 0, 220, 0)
        runCatching {
            v.vibrate(VibrationEffect.createWaveform(timings, amplitudes, 0))
        }
    }

    private fun stopVibration() {
        runCatching { vibrator?.cancel() }
    }
}

@Composable
private fun WatchCallScreen(
    state: WatchCallUiState,
    onAccept: (token: String, origin: String, callerName: String) -> Unit,
    onDecline: (token: String, origin: String) -> Unit,
    onSwitchToPhone: (token: String) -> Unit,
    onSwitchToHeadset: (headsetName: String) -> Unit
) {
    val isLine = when (state) {
        is WatchCallUiState.Ringing -> state.origin == "LINE"
        is WatchCallUiState.Answering -> state.origin == "LINE"
        is WatchCallUiState.Ongoing -> state.origin == "LINE"
        WatchCallUiState.Idle -> true
    }

    val accentColor = if (isLine) Color(0xFF06C755) else Color(0xFF1A73E8)
    val bgBrush = Brush.radialGradient(
        colors = listOf(accentColor.copy(alpha = 0.30f), Color(0xFF05070A), Color.Black)
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        when (state) {
            WatchCallUiState.Idle -> Unit

            is WatchCallUiState.Ringing -> {
                val typeLabel = when {
                    state.origin == "LINE" && state.isVideo -> "LINE 視訊來電"
                    state.origin == "LINE" -> "LINE 語音來電"
                    else -> "一般電信來電"
                }

                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Spacer(modifier = Modifier.height(2.dp))

                    // 上方：來電來源 + 圓形大頭貼 + 聯絡人姓名
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = typeLabel,
                            color = accentColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        CallerAvatar(
                            name = state.callerName,
                            avatar = state.avatar,
                            accent = accentColor
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = state.callerName,
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                        if (state.subtitle.isNotBlank() &&
                            state.subtitle != typeLabel &&
                            state.subtitle != state.callerName
                        ) {
                            Text(
                                text = state.subtitle,
                                color = Color(0xFFB0B8C4),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // 下方左右並排：左邊綠色「接聽」、右邊紅色「拒接」
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp, start = 10.dp, end = 10.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CallRoundButton(
                            iconRes = R.drawable.ic_call_accept,
                            label = "接聽",
                            backgroundColor = Color(0xFF00C853),
                            pulse = true,
                            onClick = { onAccept(state.token, state.origin, state.callerName) }
                        )
                        CallRoundButton(
                            iconRes = R.drawable.ic_call_end,
                            label = "拒接",
                            backgroundColor = Color(0xFFFF3B30),
                            pulse = false,
                            onClick = { onDecline(state.token, state.origin) }
                        )
                    }
                }
            }

            is WatchCallUiState.Answering -> {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceEvenly
                ) {
                    CallerAvatar(
                        name = state.callerName,
                        avatar = state.avatar,
                        accent = accentColor
                    )
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = state.callerName,
                            color = Color.White,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "接通並切換手錶音訊中…",
                            color = Color(0xFF4CE08A),
                            fontSize = 12.sp
                        )
                    }
                    CallRoundButton(
                        iconRes = R.drawable.ic_call_end,
                        label = "掛斷",
                        backgroundColor = Color(0xFFFF3B30),
                        pulse = false,
                        sizeDp = 52,
                        onClick = { onDecline(state.token, state.origin) }
                    )
                }
            }

            is WatchCallUiState.Ongoing -> {
                var elapsedSec by remember(state.startedAtMs) { mutableLongStateOf(0L) }
                LaunchedEffect(state.startedAtMs) {
                    while (true) {
                        elapsedSec = ((System.currentTimeMillis() - state.startedAtMs) / 1000L).coerceAtLeast(0L)
                        delay(1_000L)
                    }
                }
                val min = elapsedSec / 60
                val sec = elapsedSec % 60
                val timerText = "%02d:%02d".format(min, sec)

                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Spacer(modifier = Modifier.height(4.dp))

                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = if (isLine) "LINE 通話中" else "電信通話中",
                            color = accentColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        CallerAvatar(
                            name = state.callerName,
                            avatar = state.avatar,
                            accent = accentColor,
                            sizeDp = 50
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = state.callerName,
                            color = Color.White,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = timerText,
                            color = Color(0xFF4CE08A),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                        val hint = state.audioStatusHint
                            ?: state.btHeadsetName.takeIf { state.hasBtHeadset && it.isNotBlank() }?.let { "耳機：$it" }
                        if (!hint.isNullOrBlank()) {
                            Text(
                                text = hint,
                                color = Color(0xFF80DEEA),
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp, start = 6.dp, end = 6.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val btnSize = if (state.hasBtHeadset) 46 else 52
                        CallRoundButton(
                            iconRes = R.drawable.ic_smartphone,
                            label = if (state.hasBtHeadset) "切手機" else "切回手機",
                            backgroundColor = Color(0xFF1A73E8),
                            pulse = false,
                            sizeDp = btnSize,
                            onClick = { onSwitchToPhone(state.token) }
                        )
                        if (state.hasBtHeadset) {
                            CallRoundButton(
                                iconRes = R.drawable.ic_headphones,
                                label = "切耳機",
                                backgroundColor = Color(0xFF00BFA5),
                                pulse = false,
                                sizeDp = btnSize,
                                onClick = { onSwitchToHeadset(state.btHeadsetName) }
                            )
                        }
                        CallRoundButton(
                            iconRes = R.drawable.ic_call_end,
                            label = "掛斷",
                            backgroundColor = Color(0xFFFF3B30),
                            pulse = false,
                            sizeDp = btnSize,
                            onClick = { onDecline(state.token, state.origin) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CallerAvatar(
    name: String,
    avatar: Bitmap?,
    accent: Color,
    sizeDp: Int = 54
) {
    if (avatar != null) {
        Image(
            bitmap = avatar.asImageBitmap(),
            contentDescription = name,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(CircleShape)
        )
    } else {
        val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        Box(
            modifier = Modifier
                .size(sizeDp.dp)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        listOf(accent.copy(alpha = 0.85f), accent.copy(alpha = 0.45f))
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = initial,
                color = Color.White,
                fontSize = (sizeDp * 0.44f).sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun CallRoundButton(
    @DrawableRes iconRes: Int,
    label: String,
    backgroundColor: Color,
    pulse: Boolean,
    sizeDp: Int = 58,
    onClick: () -> Unit
) {
    val scale = if (pulse) {
        val transition = rememberInfiniteTransition(label = "ring_pulse")
        val anim by transition.animateFloat(
            initialValue = 1.0f,
            targetValue = 1.08f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 650),
                repeatMode = RepeatMode.Reverse
            ),
            label = "pulse_scale"
        )
        anim
    } else {
        1.0f
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(sizeDp.dp)
                .scale(scale)
                .clip(CircleShape)
                .background(backgroundColor)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = label,
                tint = Color.White,
                modifier = Modifier.size((sizeDp * 0.50f).dp)
            )
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            color = Color(0xFFDDE3EA),
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
