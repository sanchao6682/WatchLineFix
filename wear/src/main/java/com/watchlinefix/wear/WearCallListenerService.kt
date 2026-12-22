package com.watchlinefix.wear

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject

class WearCallListenerService : WearableListenerService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingWatchdogs = mutableListOf<Runnable>()

    override fun onDestroy() {
        cancelDelayedWatchdogs()
        super.onDestroy()
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        val path = messageEvent.path
        Log.i(TAG, "Received message: $path (${messageEvent.data.size} bytes)")

        when (path) {
            WearProtocol.PATH_CALL_INCOMING -> {
                val json = runCatching { JSONObject(String(messageEvent.data, Charsets.UTF_8)) }.getOrNull() ?: return
                val token = json.optString("token")
                val origin = json.optString("origin", "LINE")
                val callerName = json.optString("callerName", "來電")
                val subtitle = json.optString("subtitle")
                val isVideo = json.optBoolean("isVideo", false)
                val canAccept = json.optBoolean("canAccept", true)
                val canDecline = json.optBoolean("canDecline", true)

                WatchCallState.onIncoming(
                    token = token,
                    origin = origin,
                    callerName = callerName,
                    subtitle = subtitle,
                    isVideo = isVideo,
                    canAccept = canAccept,
                    canDecline = canDecline
                )
                launchIncomingCallScreen(callerName, subtitle)
            }

            WearProtocol.PATH_CALL_AVATAR -> {
                val bmp = runCatching {
                    BitmapFactory.decodeByteArray(messageEvent.data, 0, messageEvent.data.size)
                }.getOrNull()
                if (bmp != null) {
                    WatchCallState.onAvatar(bmp)
                }
            }

            WearProtocol.PATH_CALL_ONGOING -> {
                cancelDelayedWatchdogs()
                val json = runCatching { JSONObject(String(messageEvent.data, Charsets.UTF_8)) }.getOrNull() ?: return
                val token = json.optString("token")
                val callerName = json.optString("callerName", "通話中")
                WatchCallState.onOngoing(
                    token = token,
                    origin = json.optString("origin", "LINE"),
                    callerName = callerName,
                    startedAtMs = json.optLong("startedAtMs", System.currentTimeMillis()),
                    canHangup = json.optBoolean("canHangup", true),
                    hasBtHeadset = json.optBoolean("hasBtHeadset", false),
                    btHeadsetName = json.optString("btHeadsetName", "")
                )
                cancelIncomingNotification(this)
                // 通話期間保留靜音進行中通知，使用者往右滑離後仍可隨時點通知返回 WatchLineFix
                postOngoingReturnNotification(this, callerName)
                // 若使用者已主動滑開或切回原廠介面，不再把 WatchLineFix 彈回前景
                if (WatchCallState.isUserDismissed(token)) return
                // 若是透過手機端接聽（非手錶按下接聽），不強制喚醒或重拉手錶前景，讓手錶螢幕自然關閉省電
                val ongoingState = WatchCallState.state.value as? WatchCallUiState.Ongoing
                if (ongoingState?.answeredOnWatch != true) return
                // 僅在手錶接聽且目前未處於前台時才拉起，避免對已顯示的自己觸發無謂的 onPause
                if (!IncomingCallActivity.isActivityResumed) {
                    launchActivityNow()
                }
                scheduleFrontWatchdogs(
                    delaysMs = longArrayOf(350L, 950L),
                    callerName = callerName,
                    subtitle = "通話中",
                    expectOngoing = true
                )
            }

            WearProtocol.PATH_CALL_AUDIO_STATE -> {
                val json = runCatching { JSONObject(String(messageEvent.data, Charsets.UTF_8)) }.getOrNull() ?: return
                WatchCallState.onAudioState(
                    hasBtHeadset = json.optBoolean("hasBtHeadset", false),
                    btHeadsetName = json.optString("btHeadsetName", "")
                )
            }

            WearProtocol.PATH_CALL_ENDED -> {
                cancelDelayedWatchdogs()
                WatchCallState.onEnded()
                cancelAllCallNotifications(this)
            }

            WearProtocol.PATH_PONG -> {
                WatchCallState.onPongReceived()
            }
        }
    }

    private fun launchIncomingCallScreen(callerName: String, subtitle: String) {
        // 1. 最優先直接啟動全螢幕來電 Activity（趁 GMS BAL_ALLOW_TOKEN 立即啟動，省下建通知的 ~20ms）
        launchActivityNow()

        // 2. 接著補發高優先級 FullScreenIntent 通知，確保 AOD／休眠螢幕也能即時喚醒
        postFullScreenNotification(this, callerName, subtitle, forceRepost = false)

        // 3. 監控看門狗：三星原廠「未知」InCallActivity 常於來電後 ~950ms~1300ms 才彈出搶焦點；
        //    僅在偵測到 IncomingCallActivity 不在前台時才立即拉回（透過 startActivity + 重送 FSI），
        //    不會對已經在前台的自己重複觸發 onPause。
        cancelDelayedWatchdogs()
        scheduleFrontWatchdogs(
            delaysMs = longArrayOf(350L, 1_050L, 1_450L, 2_000L),
            callerName = callerName,
            subtitle = subtitle,
            expectOngoing = false
        )
    }

    private fun launchActivityNow() {
        val intent = Intent(this, IncomingCallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
        }
        runCatching { startActivity(intent) }
    }

    private fun scheduleFrontWatchdogs(
        delaysMs: LongArray,
        callerName: String,
        subtitle: String,
        expectOngoing: Boolean
    ) {
        delaysMs.forEach { delay ->
            val task = Runnable {
                val cur = WatchCallState.state.value
                val activeMatch = if (expectOngoing) {
                    cur is WatchCallUiState.Ongoing || cur is WatchCallUiState.Answering
                } else {
                    cur is WatchCallUiState.Ringing
                }
                if (activeMatch &&
                    !IncomingCallActivity.isActivityResumed &&
                    !WatchCallState.isUserDismissed()
                ) {
                    launchActivityNow()
                    repostFullScreenNotification(this, callerName, subtitle)
                }
            }
            pendingWatchdogs.add(task)
            mainHandler.postDelayed(task, delay)
        }
    }

    private fun cancelDelayedWatchdogs() {
        pendingWatchdogs.forEach { mainHandler.removeCallbacks(it) }
        pendingWatchdogs.clear()
    }

    companion object {
        private const val TAG = "WatchLineFixWear"
        const val CHANNEL_INCOMING = "watch_incoming_call"
        const val CHANNEL_ONGOING = "watch_ongoing_call"
        const val NOTIF_ID_INCOMING = 7101
        const val NOTIF_ID_ONGOING = 7102
        private var repostSeq = 0

        fun repostFullScreenNotification(context: Context, callerName: String, subtitle: String) {
            postFullScreenNotification(context, callerName, subtitle, forceRepost = true)
        }

        @SuppressLint("MissingPermission")
        fun postFullScreenNotification(
            context: Context,
            callerName: String,
            subtitle: String,
            forceRepost: Boolean
        ) {
            ensureChannel(context)
            val hasNotifPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (!hasNotifPerm) return

            val intent = Intent(context, IncomingCallActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            }
            val reqCode = if (forceRepost) 1100 + (++repostSeq % 50) else 1001
            val fullScreenPi = PendingIntent.getActivity(
                context,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val nm = NotificationManagerCompat.from(context)
            if (forceRepost) {
                nm.cancel(NOTIF_ID_INCOMING)
            }
            val notif = NotificationCompat.Builder(context, CHANNEL_INCOMING)
                .setSmallIcon(R.drawable.ic_watch_call)
                .setContentTitle(callerName)
                .setContentText(subtitle.ifBlank { "來電中" })
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setAutoCancel(true)
                .setContentIntent(fullScreenPi)
                .setFullScreenIntent(fullScreenPi, true)
                .build()
            nm.notify(NOTIF_ID_INCOMING, notif)
        }

        @SuppressLint("MissingPermission")
        fun postOngoingReturnNotification(context: Context, callerName: String) {
            ensureChannel(context)
            val hasNotifPerm = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (!hasNotifPerm) return

            val returnIntent = Intent(context, IncomingCallActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                putExtra(IncomingCallActivity.EXTRA_RETURN_TO_CALL, true)
            }
            val pi = PendingIntent.getActivity(
                context,
                1201,
                returnIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val returnAction = NotificationCompat.Action.Builder(
                R.drawable.ic_call_accept,
                "返回 WatchLineFix",
                pi
            ).build()
            val notif = NotificationCompat.Builder(context, CHANNEL_ONGOING)
                .setSmallIcon(R.drawable.ic_watch_call)
                .setContentTitle(callerName)
                .setContentText("通話中 · 點按鈕返回 WatchLineFix")
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setSilent(true)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .addAction(returnAction)
                .extend(
                    NotificationCompat.WearableExtender()
                        .addAction(returnAction)
                        .setContentAction(0)
                )
                .build()
            NotificationManagerCompat.from(context).notify(NOTIF_ID_ONGOING, notif)
        }

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            val incomingChannel = NotificationChannel(
                CHANNEL_INCOMING,
                "手錶全螢幕來電",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "接收到手機端 WatchLineFix 來電事件時喚醒全螢幕接聽介面"
                enableVibration(false) // 震動交由 IncomingCallActivity 精準控制
                setSound(null, null)
            }
            val ongoingChannel = NotificationChannel(
                CHANNEL_ONGOING,
                "進行中通話返回捷徑",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "通話期間保留於手錶通知列，方便隨時點回 WatchLineFix 通話畫面"
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(incomingChannel)
            nm.createNotificationChannel(ongoingChannel)
        }

        fun cancelIncomingNotification(context: Context) {
            NotificationManagerCompat.from(context).cancel(NOTIF_ID_INCOMING)
        }

        fun cancelAllCallNotifications(context: Context) {
            val nm = NotificationManagerCompat.from(context)
            nm.cancel(NOTIF_ID_INCOMING)
            nm.cancel(NOTIF_ID_ONGOING)
        }
    }
}
