package com.watchlinefix.service

import android.telecom.Call
import android.telecom.CallScreeningService
import com.watchlinefix.bridge.BridgeActionReceiver
import com.watchlinefix.bridge.CachedCallActions
import com.watchlinefix.bridge.CallOrigin
import com.watchlinefix.bridge.CallStateMachine
import com.watchlinefix.bridge.ContactLookupHelper
import com.watchlinefix.bridge.PendingActionStore
import com.watchlinefix.bridge.WatchNotificationBridge
import com.watchlinefix.config.AppPreferences
import com.watchlinefix.config.BridgeMode
import com.watchlinefix.diagnostics.CallEventLogger
import com.watchlinefix.wear.WearBridgeClient

class CellularCallScreeningService : CallScreeningService() {

    override fun onScreenCall(callDetails: Call.Details) {
        // 永不阻擋任何來電，第一時間放行
        respondToCall(callDetails, CallResponse.Builder().build())

        if (callDetails.callDirection != Call.Details.DIRECTION_INCOMING) return

        val rawNumber = callDetails.handle?.schemeSpecificPart?.trim()
        val contactName = ContactLookupHelper.lookupDisplayName(this, rawNumber)
        val callerDisplay = contactName ?: rawNumber ?: "一般電信來電"
        val subtitle = if (contactName != null && !rawNumber.isNullOrBlank()) rawNumber else "一般電信來電"

        CallStateMachine.onCellularScreened(rawNumber, contactName)
        CallEventLogger.log(
            source = "CALL_SCREENING",
            event = "CELLULAR_RINGING",
            packageName = packageName,
            summary = "偵測到真實電信來電：caller=$callerDisplay",
            details = "number=$rawNumber, resolvedContact=$contactName"
        )

        val settings = AppPreferences.settings.value
        if (settings.enabled &&
            settings.mode == BridgeMode.MODE_A_SMART_BRIDGE &&
            settings.bridgeCellularCalls
        ) {
            val token = "cell_screened_${System.currentTimeMillis()}"
            PendingActionStore.removeByOrigin(CallOrigin.CELLULAR)
            PendingActionStore.put(
                CachedCallActions(
                    token = token,
                    origin = CallOrigin.CELLULAR,
                    callerName = callerDisplay,
                    acceptIntent = null,
                    declineIntent = null,
                    contentIntent = null
                )
            )
            val canTelecomFallback = BridgeActionReceiver.hasAnswerCallsPermission(this)
            if (settings.useWearCompanionApp) {
                WearBridgeClient.sendIncomingCall(
                    context = this,
                    token = token,
                    origin = CallOrigin.CELLULAR,
                    callerName = callerDisplay,
                    subtitle = subtitle,
                    isVideo = false,
                    canAccept = canTelecomFallback,
                    canDecline = canTelecomFallback,
                    avatar = null
                )
            }
            WatchNotificationBridge.showCellularIncoming(
                context = this,
                token = token,
                callerDisplay = callerDisplay,
                subtitle = subtitle,
                allowTelecomFallback = canTelecomFallback,
                useNativeCallStyle = settings.useNativeCallStyleUi,
                onlyAlertOnce = false
            )
        }
    }
}
