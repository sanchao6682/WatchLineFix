package com.watchlinefix.wear

import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import com.watchlinefix.bridge.BridgeActionReceiver
import com.watchlinefix.bridge.CallOrigin
import com.watchlinefix.bridge.CallStateMachine
import com.watchlinefix.bridge.PendingActionStore
import com.watchlinefix.bridge.WatchAudioRouter
import com.watchlinefix.bridge.WatchNotificationBridge
import com.watchlinefix.config.AppPreferences
import com.watchlinefix.diagnostics.CallEventLogger
import org.json.JSONObject

/**
 * 接收來自 Galaxy Watch 端 Companion App 的控制指令（接聽、拒接／掛斷、切換手錶藍牙音訊、Ping）。
 */
class PhoneWearCommandService : WearableListenerService() {

    override fun onMessageReceived(messageEvent: MessageEvent) {
        AppPreferences.init(applicationContext)
        val path = messageEvent.path
        val raw = runCatching { String(messageEvent.data, Charsets.UTF_8) }.getOrDefault("")

        when (path) {
            WearProtocol.PATH_PING -> {
                WearBridgeClient.sendPong(this, messageEvent.sourceNodeId)
                CallEventLogger.log(
                    source = "WEAR_CMD",
                    event = "PING_OK",
                    packageName = packageName,
                    summary = "收到手錶連線測試 Ping，已回覆 Pong"
                )
            }

            WearProtocol.PATH_ACTION_ACCEPT -> handleAcceptFromWatch(raw)
            WearProtocol.PATH_ACTION_DECLINE -> handleDeclineFromWatch(raw)
            WearProtocol.PATH_ACTION_ROUTE_PHONE -> {
                WatchAudioRouter.routeToPhone(this)
                val cached = PendingActionStore.getLatestByOrigin(CallOrigin.LINE)
                    ?: PendingActionStore.getLatestByOrigin(CallOrigin.CELLULAR)
                cached?.contentIntent?.let { pi ->
                    BridgeActionReceiver.sendPendingIntentSafely(this, pi)
                }
            }
            WearProtocol.PATH_ACTION_ROUTE_HEADSET -> {
                val (ok, _) = WatchAudioRouter.routeToHeadset(this)
                if (!ok) {
                    val cached = PendingActionStore.getLatestByOrigin(CallOrigin.LINE)
                        ?: PendingActionStore.getLatestByOrigin(CallOrigin.CELLULAR)
                    cached?.contentIntent?.let { pi ->
                        BridgeActionReceiver.sendPendingIntentSafely(this, pi)
                    }
                }
            }
        }
    }

    private fun handleAcceptFromWatch(rawJson: String) {
        val json = runCatching { JSONObject(rawJson) }.getOrNull()
        val token = json?.optString("token").orEmpty()
        val origin = json?.optString("origin")
            ?.let { runCatching { CallOrigin.valueOf(it) }.getOrNull() }

        if (token.startsWith("preview_")) {
            WearBridgeClient.sendOngoingCall(
                context = this,
                token = token,
                origin = CallOrigin.LINE,
                callerName = "WatchLineFix 預覽",
                canHangup = true
            )
            return
        }

        val cached = PendingActionStore.get(token)
            ?: origin?.let { PendingActionStore.getLatestByOrigin(it) }
        val resolvedOrigin = cached?.origin ?: origin ?: CallOrigin.LINE

        val sent = cached?.acceptIntent?.let {
            BridgeActionReceiver.sendPendingIntentSafely(this, it)
        } == true

        val telecomFallback = if (!sent && resolvedOrigin == CallOrigin.CELLULAR) {
            BridgeActionReceiver.acceptCellularViaTelecom(this)
        } else {
            false
        }

        CallStateMachine.markAnsweredFromWatch()

        if (resolvedOrigin == CallOrigin.LINE) {
            WatchNotificationBridge.cancelEnhancedLineIncoming(this)
        } else {
            WatchNotificationBridge.cancelCellularIncoming(this)
        }

        if (AppPreferences.settings.value.autoRouteAudioToWatch) {
            WatchAudioRouter.scheduleRouteToWatch(this)
        }

        CallEventLogger.log(
            source = "WEAR_CMD",
            event = "WATCH_ACCEPT",
            packageName = packageName,
            summary = "手錶觸發接聽：origin=$resolvedOrigin, caller=${cached?.callerName}, usedPendingIntent=$sent, telecomFallback=$telecomFallback"
        )
    }

    private fun handleDeclineFromWatch(rawJson: String) {
        val json = runCatching { JSONObject(rawJson) }.getOrNull()
        val token = json?.optString("token").orEmpty()
        val origin = json?.optString("origin")
            ?.let { runCatching { CallOrigin.valueOf(it) }.getOrNull() }

        if (token.startsWith("preview_")) {
            WearBridgeClient.sendCallEnded(this, CallOrigin.LINE)
            return
        }

        val cached = PendingActionStore.get(token)
            ?: origin?.let { PendingActionStore.getLatestByOrigin(it) }
        val resolvedOrigin = cached?.origin ?: origin ?: CallOrigin.LINE

        val sent = cached?.declineIntent?.let {
            BridgeActionReceiver.sendPendingIntentSafely(this, it)
        } == true

        val telecomFallback = if (!sent && resolvedOrigin == CallOrigin.CELLULAR) {
            BridgeActionReceiver.endCellularViaTelecom(this)
        } else {
            false
        }

        WatchAudioRouter.clearWatchAudioRoute(this)
        if (resolvedOrigin == CallOrigin.LINE) {
            WatchNotificationBridge.cancelEnhancedLineIncoming(this)
        } else {
            WatchNotificationBridge.cancelCellularIncoming(this)
        }
        WearBridgeClient.sendCallEnded(this, resolvedOrigin)

        CallEventLogger.log(
            source = "WEAR_CMD",
            event = "WATCH_DECLINE",
            packageName = packageName,
            summary = "手錶觸發拒接／掛斷：origin=$resolvedOrigin, caller=${cached?.callerName}, usedPendingIntent=$sent, telecomFallback=$telecomFallback"
        )
    }
}
