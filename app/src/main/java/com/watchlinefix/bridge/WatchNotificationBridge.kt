package com.watchlinefix.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import com.watchlinefix.MainActivity
import com.watchlinefix.R
import com.watchlinefix.diagnostics.CallEventLogger
import java.util.concurrent.atomic.AtomicInteger

object WatchNotificationBridge {
    const val CHANNEL_CELLULAR_INCOMING = "bridge_cellular_incoming"
    const val CHANNEL_CELLULAR_MISSED = "bridge_cellular_missed"
    const val CHANNEL_LINE_ENHANCED = "bridge_line_enhanced"

    private const val NOTIF_ID_CELLULAR_INCOMING = 4101
    private const val NOTIF_ID_LINE_ENHANCED = 4102
    private const val NOTIF_ID_TEST = 4199
    private val missedNotifSeq = AtomicInteger(4200)

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val ringtoneUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val cellularIncoming = NotificationChannel(
            CHANNEL_CELLULAR_INCOMING,
            "一般電信來電橋接",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "關閉 Galaxy Wearable 原生「電話」通知後，由本 App 轉發一般電信來電至手錶"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 450, 250, 450, 250, 450)
            setSound(ringtoneUri, audioAttrs)
        }

        val cellularMissed = NotificationChannel(
            CHANNEL_CELLULAR_MISSED,
            "未接電信來電提醒",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "補發一般電信未接來電通知至手錶"
            enableVibration(true)
        }

        val lineEnhanced = NotificationChannel(
            CHANNEL_LINE_ENHANCED,
            "LINE 來電強化提醒（選用）",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "可選的強化版 LINE 來電手錶提醒（含聯絡人名稱與接聽／拒接按鈕）"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 500, 200, 500, 200, 500)
            setSound(ringtoneUri, audioAttrs)
        }

        manager.createNotificationChannels(listOf(cellularIncoming, cellularMissed, lineEnhanced))
    }

    @SuppressLint("MissingPermission")
    fun showCellularIncoming(
        context: Context,
        token: String,
        callerDisplay: String,
        subtitle: String?,
        largeIcon: Bitmap? = null,
        acceptPendingIntent: PendingIntent? = null,
        declinePendingIntent: PendingIntent? = null,
        fullScreenPendingIntent: PendingIntent? = null,
        contentPendingIntent: PendingIntent? = null,
        allowTelecomFallback: Boolean = false,
        useNativeCallStyle: Boolean = true,
        onlyAlertOnce: Boolean = false
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)
        // 清除殘留測試通知，避免 Android 自動分組造成通知被靜音折疊
        NotificationManagerCompat.from(context).cancel(NOTIF_ID_TEST)

        val effectiveAcceptPi = acceptPendingIntent
            ?: if (allowTelecomFallback) actionIntent(context, BridgeActionReceiver.ACTION_ACCEPT, token, 101) else null
        val effectiveDeclinePi = declinePendingIntent
            ?: if (allowTelecomFallback) actionIntent(context, BridgeActionReceiver.ACTION_DECLINE, token, 102) else null

        val builder = NotificationCompat.Builder(context, CHANNEL_CELLULAR_INCOMING)
            .setSmallIcon(R.drawable.ic_notification_phone)
            .setContentTitle(callerDisplay)
            .setContentText(subtitle?.takeIf { it.isNotBlank() } ?: "一般電信來電")
            .setSubText("電信通話")
            .setColor(0xFF0B57D0.toInt())
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setLocalOnly(false)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_ALL)
            .setAutoCancel(false)
            // Samsung Notification4WatchManager 會過濾 FLAG_ONGOING_EVENT，因此不可設 ongoing=true，
            // 改由通話狀態機與 TelephonyCallback 在接聽／掛斷時主動 cancel
            .setOngoing(false)
            .setOnlyAlertOnce(onlyAlertOnce)
            .setContentIntent(contentPendingIntent ?: openAppIntent(context))

        if (largeIcon != null) {
            builder.setLargeIcon(largeIcon)
        }

        val usedCallStyle = useNativeCallStyle && effectiveAcceptPi != null && effectiveDeclinePi != null
        if (usedCallStyle) {
            val callerPerson = buildCallerPerson(callerDisplay, largeIcon)
            builder.setStyle(
                NotificationCompat.CallStyle.forIncomingCall(
                    callerPerson,
                    effectiveDeclinePi!!,
                    effectiveAcceptPi!!
                )
            )
            // 復用原生 InCallUI 的 fullScreenIntent，讓三星手錶 VoIPBuilder 辨識為全螢幕來電樣式且不搶佔手機畫面
            val fsi = fullScreenPendingIntent ?: contentPendingIntent
            if (fsi != null) {
                builder.setFullScreenIntent(fsi, true)
            }
        } else {
            if (effectiveAcceptPi != null) {
                builder.addAction(
                    NotificationCompat.Action.Builder(
                        R.drawable.ic_notification_phone,
                        "接聽",
                        effectiveAcceptPi
                    ).build()
                )
            }
            if (effectiveDeclinePi != null) {
                builder.addAction(
                    NotificationCompat.Action.Builder(
                        R.drawable.ic_notification_phone,
                        "掛斷",
                        effectiveDeclinePi
                    ).build()
                )
            }
        }

        val postedWithCallStyle = if (usedCallStyle) {
            runCatching {
                NotificationManagerCompat.from(context).notify(NOTIF_ID_CELLULAR_INCOMING, builder.build())
                true
            }.getOrElse {
                // 若裝置系統要求 CallStyle 必須搭配前台服務，自動退回標準直接按鈕模式（不中斷來電）
                val fallbackBuilder = NotificationCompat.Builder(context, CHANNEL_CELLULAR_INCOMING)
                    .setSmallIcon(R.drawable.ic_notification_phone)
                    .setContentTitle(callerDisplay)
                    .setContentText(subtitle?.takeIf { it.isNotBlank() } ?: "一般電信來電")
                    .setSubText("電信通話")
                    .setColor(0xFF0B57D0.toInt())
                    .setCategory(NotificationCompat.CATEGORY_CALL)
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setLocalOnly(false)
                    .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_ALL)
                    .setOngoing(false)
                    .setAutoCancel(false)
                    .setOnlyAlertOnce(onlyAlertOnce)
                    .setContentIntent(contentPendingIntent ?: openAppIntent(context))
                    .apply {
                        if (largeIcon != null) setLargeIcon(largeIcon)
                        addAction(R.drawable.ic_notification_phone, "接聽", effectiveAcceptPi!!)
                        addAction(R.drawable.ic_notification_phone, "掛斷", effectiveDeclinePi!!)
                    }
                NotificationManagerCompat.from(context).notify(NOTIF_ID_CELLULAR_INCOMING, fallbackBuilder.build())
                false
            }
        } else {
            NotificationManagerCompat.from(context).notify(NOTIF_ID_CELLULAR_INCOMING, builder.build())
            false
        }

        CallEventLogger.log(
            source = "BRIDGE",
            event = "CELLULAR_BRIDGED",
            packageName = context.packageName,
            summary = "已發送一般電信來電橋接通知：caller=$callerDisplay",
            details = "subtitle=$subtitle, callStyle=$postedWithCallStyle, directAccept=${acceptPendingIntent != null}, directDecline=${declinePendingIntent != null}, hasFsi=${fullScreenPendingIntent != null || contentPendingIntent != null}, token=$token"
        )
    }

    fun cancelCellularIncoming(context: Context) {
        NotificationManagerCompat.from(context).cancel(NOTIF_ID_CELLULAR_INCOMING)
    }

    @SuppressLint("MissingPermission")
    fun showMissedCellularCall(
        context: Context,
        callerDisplay: String,
        subtitle: String?
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)

        val notification = NotificationCompat.Builder(context, CHANNEL_CELLULAR_MISSED)
            .setSmallIcon(R.drawable.ic_notification_phone)
            .setContentTitle("未接來電：$callerDisplay")
            .setContentText(subtitle?.takeIf { it.isNotBlank() } ?: "一般電信未接來電")
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context))
            .build()

        NotificationManagerCompat.from(context).notify(missedNotifSeq.incrementAndGet(), notification)
        CallEventLogger.log(
            source = "BRIDGE",
            event = "MISSED_BRIDGED",
            packageName = context.packageName,
            summary = "已補發未接來電通知：caller=$callerDisplay",
            details = "subtitle=$subtitle"
        )
    }

    @SuppressLint("MissingPermission")
    fun showEnhancedLineIncoming(
        context: Context,
        token: String,
        callerName: String,
        isVideo: Boolean,
        largeIcon: Bitmap? = null,
        acceptPendingIntent: PendingIntent?,
        declinePendingIntent: PendingIntent?,
        fullScreenPendingIntent: PendingIntent? = null,
        contentPendingIntent: PendingIntent? = null,
        useNativeCallStyle: Boolean = true,
        onlyAlertOnce: Boolean = false
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)
        NotificationManagerCompat.from(context).cancel(NOTIF_ID_TEST)

        val callTypeLabel = if (isVideo) "LINE 視訊來電" else "LINE 語音來電"
        val builder = NotificationCompat.Builder(context, CHANNEL_LINE_ENHANCED)
            .setSmallIcon(R.drawable.ic_notification_line)
            .setContentTitle(callerName)
            .setContentText(callTypeLabel)
            .setSubText("LINE")
            .setColor(0xFF06C755.toInt())
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setLocalOnly(false)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_ALL)
            // 同上：避免被 Samsung Notification4WatchManager 依 onGoing 規則攔截
            .setOngoing(false)
            .setAutoCancel(false)
            .setOnlyAlertOnce(onlyAlertOnce)
            .setContentIntent(contentPendingIntent ?: openAppIntent(context))

        if (largeIcon != null) {
            builder.setLargeIcon(largeIcon)
        }

        // 直接掛載 LINE 原生 accept/decline PendingIntent，避免經由 BroadcastReceiver 轉發遭 Android 15 BAL 阻擋
        val usedCallStyle = useNativeCallStyle && acceptPendingIntent != null && declinePendingIntent != null
        if (usedCallStyle) {
            val callerPerson = buildCallerPerson(callerName, largeIcon)
            builder.setStyle(
                NotificationCompat.CallStyle.forIncomingCall(
                    callerPerson,
                    declinePendingIntent!!,
                    acceptPendingIntent!!
                ).setIsVideo(isVideo)
            )
            // 復用 LINE 原生 fullScreenIntent，不搶佔手機畫面，同時讓手錶 VoIPBuilder 啟用原廠全螢幕來電樣式
            val fsi = fullScreenPendingIntent ?: contentPendingIntent
            if (fsi != null) {
                builder.setFullScreenIntent(fsi, true)
            }
        } else {
            if (acceptPendingIntent != null) {
                builder.addAction(
                    NotificationCompat.Action.Builder(
                        R.drawable.ic_notification_line,
                        "接聽",
                        acceptPendingIntent
                    ).build()
                )
            }
            if (declinePendingIntent != null) {
                builder.addAction(
                    NotificationCompat.Action.Builder(
                        R.drawable.ic_notification_line,
                        "拒接",
                        declinePendingIntent
                    ).build()
                )
            }
        }

        val postedWithCallStyle = if (usedCallStyle) {
            runCatching {
                NotificationManagerCompat.from(context).notify(NOTIF_ID_LINE_ENHANCED, builder.build())
                true
            }.getOrElse {
                val fallbackBuilder = NotificationCompat.Builder(context, CHANNEL_LINE_ENHANCED)
                    .setSmallIcon(R.drawable.ic_notification_line)
                    .setContentTitle(callerName)
                    .setContentText(callTypeLabel)
                    .setSubText("LINE")
                    .setColor(0xFF06C755.toInt())
                    .setCategory(NotificationCompat.CATEGORY_CALL)
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setLocalOnly(false)
                    .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_ALL)
                    .setOngoing(false)
                    .setAutoCancel(false)
                    .setOnlyAlertOnce(onlyAlertOnce)
                    .setContentIntent(contentPendingIntent ?: openAppIntent(context))
                    .apply {
                        if (largeIcon != null) setLargeIcon(largeIcon)
                        addAction(R.drawable.ic_notification_line, "接聽", acceptPendingIntent!!)
                        addAction(R.drawable.ic_notification_line, "拒接", declinePendingIntent!!)
                    }
                NotificationManagerCompat.from(context).notify(NOTIF_ID_LINE_ENHANCED, fallbackBuilder.build())
                false
            }
        } else {
            NotificationManagerCompat.from(context).notify(NOTIF_ID_LINE_ENHANCED, builder.build())
            false
        }

        CallEventLogger.log(
            source = "BRIDGE",
            event = "LINE_ENHANCED_POSTED",
            packageName = context.packageName,
            summary = "已發送 LINE 來電強化通知：caller=$callerName ($callTypeLabel)",
            details = "callStyle=$postedWithCallStyle, directAccept=${acceptPendingIntent != null}, directDecline=${declinePendingIntent != null}, hasFsi=${fullScreenPendingIntent != null || contentPendingIntent != null}"
        )
    }

    private fun buildCallerPerson(name: String, avatar: Bitmap?): Person {
        return Person.Builder()
            .setName(name)
            .setImportant(true)
            .apply {
                if (avatar != null) {
                    setIcon(IconCompat.createWithBitmap(avatar))
                }
            }
            .build()
    }

    fun cancelEnhancedLineIncoming(context: Context) {
        NotificationManagerCompat.from(context).cancel(NOTIF_ID_LINE_ENHANCED)
    }

    @SuppressLint("MissingPermission")
    fun sendWatchSyncTestNotification(context: Context) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)

        val notification = NotificationCompat.Builder(context, CHANNEL_CELLULAR_INCOMING)
            .setSmallIcon(R.drawable.ic_notification_phone)
            .setContentTitle("WatchLineFix 測試通知")
            .setContentText("若 Galaxy Watch 收到這則通知，代表橋接同步設定正常！")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context))
            .build()

        NotificationManagerCompat.from(context).notify(NOTIF_ID_TEST, notification)
        CallEventLogger.log(
            source = "BRIDGE",
            event = "TEST_SENT",
            packageName = context.packageName,
            summary = "已送出手錶同步測試通知"
        )
    }

    private fun actionIntent(
        context: Context,
        action: String,
        token: String,
        requestCode: Int
    ): PendingIntent {
        val intent = Intent(context, BridgeActionReceiver::class.java).apply {
            this.action = action
            putExtra(BridgeActionReceiver.EXTRA_CALL_TOKEN, token)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openAppIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun canPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }
}
