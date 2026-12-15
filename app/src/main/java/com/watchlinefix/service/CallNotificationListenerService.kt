package com.watchlinefix.service

import android.Manifest
import android.app.Notification
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.watchlinefix.bridge.BridgeActionReceiver
import com.watchlinefix.bridge.CachedCallActions
import com.watchlinefix.bridge.CallOrigin
import com.watchlinefix.bridge.CallStateMachine
import com.watchlinefix.bridge.PendingActionStore
import com.watchlinefix.bridge.WatchAudioRouter
import com.watchlinefix.bridge.WatchNotificationBridge
import com.watchlinefix.config.AppPreferences
import com.watchlinefix.diagnostics.CallEventLogger
import com.watchlinefix.parser.InCallNotificationParser
import com.watchlinefix.parser.InCallParseResult
import com.watchlinefix.parser.LineCallParseResult
import com.watchlinefix.parser.LineNotificationParser
import com.watchlinefix.parser.NotificationSnapshot
import com.watchlinefix.wear.WearBridgeClient

class CallNotificationListenerService : NotificationListenerService() {

    private var telephonyCallback: TelephonyCallback? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingLineEndRunnable: Runnable? = null

    override fun onListenerConnected() {
        super.onListenerConnected()
        CallStateMachine.setListenerConnected(true)
        ensureTelephonyCallbackRegistered()
        WearBridgeClient.warmUp(this)
        CallEventLogger.log(
            source = "NLS",
            event = "CONNECTED",
            packageName = packageName,
            summary = "通知監聽服務已連線就緒"
        )
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        unregisterTelephonyCallback()
        CallStateMachine.setListenerConnected(false)
        CallEventLogger.log(
            source = "NLS",
            event = "DISCONNECTED",
            packageName = packageName,
            summary = "通知監聽服務已中斷連線"
        )
    }

    override fun onDestroy() {
        cancelPendingLineEnd()
        unregisterTelephonyCallback()
        super.onDestroy()
    }

    private fun cancelPendingLineEnd() {
        pendingLineEndRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingLineEndRunnable = null
    }

    private fun ensureTelephonyCallbackRegistered() {
        if (telephonyCallback != null) return
        val hasReadPhoneState = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasReadPhoneState) return

        val telephonyManager = getSystemService(TelephonyManager::class.java) ?: return
        val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                when (state) {
                    TelephonyManager.CALL_STATE_RINGING -> {
                        CallStateMachine.onTelephonyRinging()
                        CallEventLogger.log(
                            source = "TELEPHONY",
                            event = "CALL_RINGING",
                            packageName = packageName,
                            summary = "系統回報電信來電響鈴中，準備即時橋接"
                        )
                    }

                    TelephonyManager.CALL_STATE_OFFHOOK -> {
                        CallStateMachine.clearTelephonyRinging()
                        if (CallStateMachine.isCellularRinging()) {
                            val ringingStatus = CallStateMachine.status.value as? com.watchlinefix.bridge.ActiveCallStatus.CellularRinging
                            CallStateMachine.onCellularOngoing(key = null)
                            WatchNotificationBridge.cancelCellularIncoming(this@CallNotificationListenerService)
                            val settings = AppPreferences.settings.value
                            if (settings.enabled && settings.useWearCompanionApp) {
                                WearBridgeClient.sendOngoingCall(
                                    context = this@CallNotificationListenerService,
                                    token = "cell_active",
                                    origin = CallOrigin.CELLULAR,
                                    callerName = ringingStatus?.callerDisplay ?: "一般電信通話",
                                    canHangup = BridgeActionReceiver.hasAnswerCallsPermission(this@CallNotificationListenerService)
                                )
                            }
                            if (settings.autoRouteAudioToWatch && CallStateMachine.wasRecentlyAnsweredFromWatch()) {
                                WatchAudioRouter.scheduleRouteToWatch(this@CallNotificationListenerService)
                            }
                            CallEventLogger.log(
                                source = "TELEPHONY",
                                event = "CALL_OFFHOOK",
                                packageName = packageName,
                                summary = "電信通話已接通，自動清除響鈴橋接通知"
                            )
                        }
                    }

                    TelephonyManager.CALL_STATE_IDLE -> {
                        CallStateMachine.clearTelephonyRinging()
                        val wasRinging = CallStateMachine.onCellularEnded(null)
                        WatchNotificationBridge.cancelCellularIncoming(this@CallNotificationListenerService)
                        PendingActionStore.removeByOrigin(CallOrigin.CELLULAR)
                        val curStatus = CallStateMachine.status.value
                        if (curStatus is com.watchlinefix.bridge.ActiveCallStatus.LineOngoing ||
                            curStatus is com.watchlinefix.bridge.ActiveCallStatus.LineRinging
                        ) {
                            // 若手機端掛斷 LINE 通話，Telecom 會送出 CALL_STATE_IDLE；
                            // 延遲 300ms 檢查 LINE 是否已無通話通知，避免漏送 /call/ended 導致手錶停在通話中
                            mainHandler.postDelayed({
                                val stillHasLineCallNotif = runCatching {
                                    activeNotifications.orEmpty().any { sbn ->
                                        sbn.packageName == LineNotificationParser.LINE_PACKAGE &&
                                            (sbn.notification.category == Notification.CATEGORY_CALL ||
                                                sbn.notification.channelId.orEmpty().contains("VoIP", ignoreCase = true))
                                    }
                                }.getOrDefault(false)
                                if (!stillHasLineCallNotif && CallStateMachine.onLineEnded(null)) {
                                    cancelPendingLineEnd()
                                    WatchAudioRouter.clearWatchAudioRoute(this@CallNotificationListenerService)
                                    PendingActionStore.removeByOrigin(CallOrigin.LINE)
                                    if (AppPreferences.settings.value.useWearCompanionApp) {
                                        WearBridgeClient.sendCallEnded(this@CallNotificationListenerService, CallOrigin.LINE)
                                    }
                                    CallEventLogger.log(
                                        source = "TELEPHONY",
                                        event = "LINE_CALL_IDLE_SYNC",
                                        packageName = packageName,
                                        summary = "偵測系統回到 IDLE 且 LINE 已無通話通知，已同步結束手錶通話畫面"
                                    )
                                }
                            }, 300L)
                        } else if (!CallStateMachine.isLineCallActiveOrRecent()) {
                            WatchAudioRouter.clearWatchAudioRoute(this@CallNotificationListenerService)
                            if (AppPreferences.settings.value.useWearCompanionApp) {
                                WearBridgeClient.sendCallEnded(this@CallNotificationListenerService, CallOrigin.CELLULAR)
                            }
                        }
                        if (wasRinging != null) {
                            CallEventLogger.log(
                                source = "TELEPHONY",
                                event = "CALL_IDLE",
                                packageName = packageName,
                                summary = "電信響鈴結束（待機），自動清除橋接通知：caller=${wasRinging.callerDisplay}"
                            )
                        }
                    }
                }
            }
        }
        runCatching {
            telephonyManager.registerTelephonyCallback(mainExecutor, callback)
            telephonyCallback = callback
        }
    }

    private fun unregisterTelephonyCallback() {
        val cb = telephonyCallback ?: return
        telephonyCallback = null
        val telephonyManager = getSystemService(TelephonyManager::class.java) ?: return
        runCatching {
            telephonyManager.unregisterTelephonyCallback(cb)
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == packageName) return

        when (sbn.packageName) {
            LineNotificationParser.LINE_PACKAGE -> handleLineNotification(sbn)
            in InCallNotificationParser.DIALER_PACKAGES -> {
                val settings = AppPreferences.settings.value
                if (settings.bridgeCellularCalls || settings.bridgeMissedCellularCalls) {
                    handleDialerNotification(sbn)
                }
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (sbn.packageName == packageName) return

        when (sbn.packageName) {
            LineNotificationParser.LINE_PACKAGE -> {
                val wasRinging = CallStateMachine.status.value is com.watchlinefix.bridge.ActiveCallStatus.LineRinging
                if (CallStateMachine.onLineEnded(sbn.key)) {
                    WatchNotificationBridge.cancelEnhancedLineIncoming(this)
                    // LINE 接通時（無論在手機或手錶 HFP 接聽）會先移除 VoIP.01.Incoming、約 200~300ms 後才發 VoIP.02.Ongoing；
                    // 只要先前處於響鈴狀態，就先緩衝 700ms 再送 /call/ended，避免誤關手錶畫面與清空 LINE 頭像！
                    if (wasRinging || CallStateMachine.wasRecentlyAnsweredFromWatch()) {
                        cancelPendingLineEnd()
                        val task = Runnable {
                            if (CallStateMachine.status.value !is com.watchlinefix.bridge.ActiveCallStatus.LineOngoing &&
                                CallStateMachine.status.value !is com.watchlinefix.bridge.ActiveCallStatus.LineRinging
                            ) {
                                WatchAudioRouter.clearWatchAudioRoute(this)
                                PendingActionStore.removeByOrigin(CallOrigin.LINE)
                                if (AppPreferences.settings.value.useWearCompanionApp) {
                                    WearBridgeClient.sendCallEnded(this, CallOrigin.LINE)
                                }
                            }
                        }
                        pendingLineEndRunnable = task
                        mainHandler.postDelayed(task, 700L)
                        CallEventLogger.log(
                            source = "LINE_NLS",
                            event = "CALL_HANDOFF_WAIT",
                            packageName = sbn.packageName,
                            summary = "LINE 響鈴通知移除（等待 700ms 確認是否進入通話中）"
                        )
                    } else {
                        WatchAudioRouter.clearWatchAudioRoute(this)
                        PendingActionStore.removeByOrigin(CallOrigin.LINE)
                        if (AppPreferences.settings.value.useWearCompanionApp) {
                            WearBridgeClient.sendCallEnded(this, CallOrigin.LINE)
                        }
                        CallEventLogger.log(
                            source = "LINE_NLS",
                            event = "CALL_ENDED",
                            packageName = sbn.packageName,
                            summary = "LINE 來電通知已結束／移除"
                        )
                    }
                }
            }

            in InCallNotificationParser.DIALER_PACKAGES -> {
                val missedRinging = CallStateMachine.onCellularEnded(sbn.key)
                if (missedRinging != null) {
                    WatchNotificationBridge.cancelCellularIncoming(this)
                    WatchAudioRouter.clearWatchAudioRoute(this)
                    PendingActionStore.removeByOrigin(CallOrigin.CELLULAR)
                    if (AppPreferences.settings.value.useWearCompanionApp) {
                        WearBridgeClient.sendCallEnded(this, CallOrigin.CELLULAR)
                    }
                    CallEventLogger.log(
                        source = "INCALLUI_NLS",
                        event = "CALL_REMOVED",
                        packageName = sbn.packageName,
                        summary = "電信通話通知移除：caller=${missedRinging.callerDisplay}"
                    )
                }
            }
        }
    }

    private fun handleLineNotification(sbn: StatusBarNotification) {
        val snapshot = NotificationSnapshot.from(sbn)
        val parsed = LineNotificationParser.parse(snapshot)
        val settings = AppPreferences.settings.value

        when (parsed) {
            LineCallParseResult.NotACall -> {
                // 為保護聊天隱私，一般聊天訊息不寫入除錯日誌；僅在看起來屬於通話頻道時才記錄
                val isCallLike = snapshot.category == Notification.CATEGORY_CALL ||
                    snapshot.channelId.orEmpty().contains("call", ignoreCase = true)
                if (isCallLike && settings.verboseDiagnostics) {
                    CallEventLogger.log(
                        source = "LINE_NLS",
                        event = "UNMATCHED_CALL_CHANNEL",
                        packageName = sbn.packageName,
                        summary = "LINE 通話頻道通知未命中解析規則",
                        details = snapshot.toDebugString()
                    )
                }
            }

            is LineCallParseResult.IncomingCall -> {
                cancelPendingLineEnd()
                val isNewIncoming = CallStateMachine.onLineIncoming(sbn.key, parsed.callerName, parsed.isVideoCall)

                val actions = sbn.notification.actions
                val acceptPi = parsed.acceptActionIndex?.let { actions?.getOrNull(it)?.actionIntent }
                val declinePi = parsed.declineActionIndex?.let { actions?.getOrNull(it)?.actionIntent }
                val token = "line_${sbn.key.hashCode()}"

                // 最優先直推手錶端 /call/incoming（不等待頭像解碼與除錯字串組裝，將手錶顯示延遲壓到最低！）
                if (settings.enabled && settings.useWearCompanionApp && isNewIncoming) {
                    WearBridgeClient.sendIncomingCall(
                        context = this,
                        token = token,
                        origin = CallOrigin.LINE,
                        callerName = parsed.callerName,
                        subtitle = if (parsed.isVideoCall) "LINE 視訊來電" else "LINE 語音來電",
                        isVideo = parsed.isVideoCall,
                        canAccept = acceptPi != null,
                        canDecline = declinePi != null,
                        avatar = null
                    )
                    // 頭像解碼與壓縮改到背景執行緒非同步補送，完全不卡來電彈出
                    val notifRef = sbn.notification
                    WearBridgeClient.sendAvatarAsync(this) { extractLargeIconBitmap(notifRef) }
                }

                PendingActionStore.removeByOrigin(CallOrigin.LINE)
                PendingActionStore.put(
                    CachedCallActions(
                        token = token,
                        origin = CallOrigin.LINE,
                        callerName = parsed.callerName,
                        acceptIntent = acceptPi,
                        declineIntent = declinePi,
                        contentIntent = sbn.notification.contentIntent
                    )
                )

                if (isNewIncoming || settings.verboseDiagnostics) {
                    CallEventLogger.log(
                        source = "LINE_NLS",
                        event = if (isNewIncoming) "INCOMING_CALL" else "INCOMING_CALL_UPDATE",
                        packageName = sbn.packageName,
                        summary = "偵測到 LINE 來電：caller=${parsed.callerName} (video=${parsed.isVideoCall})",
                        details = if (settings.verboseDiagnostics) snapshot.toDebugString() else ""
                    )
                }

                if (!settings.enabled) return

                if (settings.enhanceLineNotifications && !settings.useWearCompanionApp) {
                    WatchNotificationBridge.showEnhancedLineIncoming(
                        context = this,
                        token = token,
                        callerName = parsed.callerName,
                        isVideo = parsed.isVideoCall,
                        largeIcon = extractLargeIconBitmap(sbn.notification),
                        acceptPendingIntent = acceptPi,
                        declinePendingIntent = declinePi,
                        fullScreenPendingIntent = sbn.notification.fullScreenIntent,
                        contentPendingIntent = sbn.notification.contentIntent,
                        useNativeCallStyle = settings.useNativeCallStyleUi,
                        onlyAlertOnce = !isNewIncoming
                    )
                }
            }

            is LineCallParseResult.OngoingCall -> {
                cancelPendingLineEnd()
                val isNewOngoing = CallStateMachine.onLineOngoing(sbn.key, parsed.callerName)
                WatchNotificationBridge.cancelEnhancedLineIncoming(this)

                val actions = sbn.notification.actions
                val hangupPi = parsed.hangupActionIndex?.let { actions?.getOrNull(it)?.actionIntent }
                val ongoingToken = "line_${sbn.key.hashCode()}"
                if (hangupPi != null) {
                    PendingActionStore.removeByOrigin(CallOrigin.LINE)
                    PendingActionStore.put(
                        CachedCallActions(
                            token = ongoingToken,
                            origin = CallOrigin.LINE,
                            callerName = parsed.callerName,
                            acceptIntent = null,
                            declineIntent = hangupPi,
                            contentIntent = sbn.notification.contentIntent
                        )
                    )
                }

                // 僅在剛進入通話中時推送至手錶，避免 LINE 通話中通知每秒更新時把使用者已滑開的 WatchLineFix 彈回前景
                if (isNewOngoing && settings.enabled && settings.useWearCompanionApp) {
                    val (hasBtHeadset, btHeadsetName) = WatchAudioRouter.getExternalBtHeadsetInfo(this)
                    WearBridgeClient.sendOngoingCall(
                        context = this,
                        token = ongoingToken,
                        origin = CallOrigin.LINE,
                        callerName = parsed.callerName,
                        canHangup = hangupPi != null,
                        avatar = null,
                        hasBtHeadset = hasBtHeadset,
                        btHeadsetName = btHeadsetName
                    )
                    val notifRef = sbn.notification
                    WearBridgeClient.sendAvatarAsync(this) { extractLargeIconBitmap(notifRef) }
                    WatchAudioRouter.startMonitoringHeadset(this) { hasHeadset, headsetName ->
                        WearBridgeClient.sendAudioState(this, hasHeadset, headsetName)
                    }
                }

                if (isNewOngoing || settings.verboseDiagnostics) {
                    CallEventLogger.log(
                        source = "LINE_NLS",
                        event = "ONGOING_CALL",
                        packageName = sbn.packageName,
                        summary = "LINE 已進入通話中：caller=${parsed.callerName}",
                        details = if (settings.verboseDiagnostics) snapshot.toDebugString() else ""
                    )
                }
            }

            is LineCallParseResult.MissedCall -> {
                // 未接來電通知通常與原本響鈴通知的 key 不同，傳入 null 確保狀態機正確歸位
                CallStateMachine.onLineEnded(null)
                WatchNotificationBridge.cancelEnhancedLineIncoming(this)
                WatchAudioRouter.clearWatchAudioRoute(this)
                PendingActionStore.removeByOrigin(CallOrigin.LINE)
                if (settings.useWearCompanionApp) {
                    WearBridgeClient.sendCallEnded(this, CallOrigin.LINE)
                }
                CallEventLogger.log(
                    source = "LINE_NLS",
                    event = "MISSED_CALL",
                    packageName = sbn.packageName,
                    summary = "LINE 未接來電：caller=${parsed.callerName}",
                    details = snapshot.toDebugString()
                )
            }
        }
    }

    private fun handleDialerNotification(sbn: StatusBarNotification) {
        ensureTelephonyCallbackRegistered()
        val snapshot = NotificationSnapshot.from(sbn)
        val isLineActive = CallStateMachine.isLineCallActiveOrRecent()
        val isTelephonyRinging = CallStateMachine.isTelephonyRinging()
        val parsed = InCallNotificationParser.parse(
            snapshot = snapshot,
            isLineCallActive = isLineActive,
            isTelephonyRinging = isTelephonyRinging
        )
        val settings = AppPreferences.settings.value

        when (parsed) {
            InCallParseResult.NotRelevant -> Unit

            InCallParseResult.BlankUnknownCall -> {
                CallEventLogger.log(
                    source = "INCALLUI_NLS",
                    event = "IGNORED_BLANK",
                    packageName = sbn.packageName,
                    summary = "略過空白／未知系統通話通知（lineActive=$isLineActive）",
                    details = snapshot.toDebugString()
                )
            }

            is InCallParseResult.RealCellularIncoming -> {
                val (screenedName, screenedNumber) = CallStateMachine.getRecentScreenedInfo()
                val display = parsed.callerDisplay.ifBlank { screenedName ?: screenedNumber ?: "一般電信來電" }
                val subtitle = parsed.subtitle ?: screenedNumber

                val isNewCellular = CallStateMachine.onCellularIncomingFromNotification(sbn.key, display, subtitle)

                val actions = sbn.notification.actions
                val acceptPi = parsed.acceptActionIndex?.let { actions?.getOrNull(it)?.actionIntent }
                val declinePi = parsed.declineActionIndex?.let { actions?.getOrNull(it)?.actionIntent }
                val token = "cell_${sbn.key.hashCode()}"

                PendingActionStore.removeByOrigin(CallOrigin.CELLULAR)
                PendingActionStore.put(
                    CachedCallActions(
                        token = token,
                        origin = CallOrigin.CELLULAR,
                        callerName = display,
                        acceptIntent = acceptPi,
                        declineIntent = declinePi,
                        contentIntent = sbn.notification.contentIntent
                    )
                )

                CallEventLogger.log(
                    source = "INCALLUI_NLS",
                    event = if (isNewCellular) "CELLULAR_INCOMING" else "CELLULAR_INCOMING_UPDATE",
                    packageName = sbn.packageName,
                    summary = "偵測到真實電信來電通知：caller=$display",
                    details = snapshot.toDebugString()
                )

                if (settings.enabled && settings.bridgeCellularCalls) {
                    val avatar = extractLargeIconBitmap(sbn.notification)
                    val canTelecomFallback = BridgeActionReceiver.hasAnswerCallsPermission(this)
                    if (settings.useWearCompanionApp && isNewCellular) {
                        WearBridgeClient.sendIncomingCall(
                            context = this,
                            token = token,
                            origin = CallOrigin.CELLULAR,
                            callerName = display,
                            subtitle = subtitle ?: "一般電信來電",
                            isVideo = false,
                            canAccept = acceptPi != null || canTelecomFallback,
                            canDecline = declinePi != null || canTelecomFallback,
                            avatar = avatar
                        )
                    }
                    if (!settings.useWearCompanionApp) {
                        WatchNotificationBridge.showCellularIncoming(
                            context = this,
                            token = token,
                            callerDisplay = display,
                            subtitle = subtitle,
                            largeIcon = avatar,
                            acceptPendingIntent = acceptPi,
                            declinePendingIntent = declinePi,
                            fullScreenPendingIntent = sbn.notification.fullScreenIntent,
                            contentPendingIntent = sbn.notification.contentIntent,
                            allowTelecomFallback = canTelecomFallback,
                            useNativeCallStyle = settings.useNativeCallStyleUi,
                            onlyAlertOnce = !isNewCellular
                        )
                    }
                }
            }

            is InCallParseResult.RealCellularOngoing -> {
                CallStateMachine.onCellularOngoing(sbn.key, parsed.callerDisplay)
                WatchNotificationBridge.cancelCellularIncoming(this)
                val actions = sbn.notification.actions
                val hangupPi = parsed.hangupActionIndex?.let { actions?.getOrNull(it)?.actionIntent }
                val ongoingToken = "cell_${sbn.key.hashCode()}"
                PendingActionStore.removeByOrigin(CallOrigin.CELLULAR)
                PendingActionStore.put(
                    CachedCallActions(
                        token = ongoingToken,
                        origin = CallOrigin.CELLULAR,
                        callerName = parsed.callerDisplay,
                        acceptIntent = null,
                        declineIntent = hangupPi,
                        contentIntent = sbn.notification.contentIntent
                    )
                )
                if (settings.enabled && settings.useWearCompanionApp) {
                    val (hasBtHeadset, btHeadsetName) = WatchAudioRouter.getExternalBtHeadsetInfo(this)
                    WearBridgeClient.sendOngoingCall(
                        context = this,
                        token = ongoingToken,
                        origin = CallOrigin.CELLULAR,
                        callerName = parsed.callerDisplay,
                        canHangup = hangupPi != null || BridgeActionReceiver.hasAnswerCallsPermission(this),
                        hasBtHeadset = hasBtHeadset,
                        btHeadsetName = btHeadsetName
                    )
                    WatchAudioRouter.startMonitoringHeadset(this) { hasHeadset, headsetName ->
                        WearBridgeClient.sendAudioState(this, hasHeadset, headsetName)
                    }
                }
                if (settings.autoRouteAudioToWatch && CallStateMachine.wasRecentlyAnsweredFromWatch()) {
                    WatchAudioRouter.scheduleRouteToWatch(this)
                }
                CallEventLogger.log(
                    source = "INCALLUI_NLS",
                    event = "CELLULAR_ONGOING",
                    packageName = sbn.packageName,
                    summary = "一般電信已接通：caller=${parsed.callerDisplay}"
                )
            }

            is InCallParseResult.RealMissedCall -> {
                // 未接來電通知通常與響鈴通知有不同的 key，傳入 null 確保清除響鈴狀態
                CallStateMachine.onCellularEnded(null)
                WatchNotificationBridge.cancelCellularIncoming(this)
                WatchAudioRouter.clearWatchAudioRoute(this)
                PendingActionStore.removeByOrigin(CallOrigin.CELLULAR)
                if (settings.useWearCompanionApp) {
                    WearBridgeClient.sendCallEnded(this, CallOrigin.CELLULAR)
                }
                CallEventLogger.log(
                    source = "INCALLUI_NLS",
                    event = "CELLULAR_MISSED",
                    packageName = sbn.packageName,
                    summary = "偵測到電信未接來電：caller=${parsed.callerDisplay}",
                    details = snapshot.toDebugString()
                )

                if (settings.enabled && settings.bridgeMissedCellularCalls) {
                    WatchNotificationBridge.showMissedCellularCall(
                        context = this,
                        callerDisplay = parsed.callerDisplay,
                        subtitle = parsed.subtitle
                    )
                }
            }
        }
    }

    private fun extractLargeIconBitmap(notification: Notification): Bitmap? {
        return runCatching {
            val icon = notification.getLargeIcon() ?: return null
            val drawable = icon.loadDrawable(this) ?: return null
            if (drawable is BitmapDrawable) {
                drawable.bitmap
            } else {
                val width = drawable.intrinsicWidth.coerceAtLeast(1)
                val height = drawable.intrinsicHeight.coerceAtLeast(1)
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bmp ->
                    val canvas = Canvas(bmp)
                    drawable.setBounds(0, 0, canvas.width, canvas.height)
                    drawable.draw(canvas)
                }
            }
        }.getOrNull()
    }
}
