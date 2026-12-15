package com.watchlinefix.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import com.watchlinefix.diagnostics.CallEventLogger

class BridgeActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val token = intent.getStringExtra(EXTRA_CALL_TOKEN) ?: return
        val cached = PendingActionStore.get(token)

        when (action) {
            ACTION_ACCEPT -> handleAccept(context, token, cached)
            ACTION_DECLINE -> handleDecline(context, token, cached)
        }
    }

    private fun handleAccept(context: Context, token: String, cached: CachedCallActions?) {
        val sent = cached?.acceptIntent?.let { sendPendingIntentSafely(context, it) } == true
        val telecomFallback = if (!sent && cached?.origin == CallOrigin.CELLULAR) {
            acceptCellularViaTelecom(context)
        } else {
            false
        }

        if (com.watchlinefix.config.AppPreferences.settings.value.autoRouteAudioToWatch) {
            WatchAudioRouter.scheduleRouteToWatch(context)
        }

        if (cached?.origin == CallOrigin.LINE) {
            WatchNotificationBridge.cancelEnhancedLineIncoming(context)
        } else {
            WatchNotificationBridge.cancelCellularIncoming(context)
        }
        PendingActionStore.remove(token)

        CallEventLogger.log(
            source = "BRIDGE",
            event = "ACTION_ACCEPT",
            packageName = context.packageName,
            summary = "觸發接聽：origin=${cached?.origin}, caller=${cached?.callerName}, usedPendingIntent=$sent, telecomFallback=$telecomFallback"
        )
    }

    private fun handleDecline(context: Context, token: String, cached: CachedCallActions?) {
        val sent = cached?.declineIntent?.let { sendPendingIntentSafely(context, it) } == true
        val telecomFallback = if (!sent && cached?.origin == CallOrigin.CELLULAR) {
            endCellularViaTelecom(context)
        } else {
            false
        }

        WatchAudioRouter.clearWatchAudioRoute(context)

        if (cached?.origin == CallOrigin.LINE) {
            WatchNotificationBridge.cancelEnhancedLineIncoming(context)
        } else {
            WatchNotificationBridge.cancelCellularIncoming(context)
        }
        PendingActionStore.remove(token)

        CallEventLogger.log(
            source = "BRIDGE",
            event = "ACTION_DECLINE",
            packageName = context.packageName,
            summary = "觸發拒接／掛斷：origin=${cached?.origin}, caller=${cached?.callerName}, usedPendingIntent=$sent, telecomFallback=$telecomFallback"
        )
    }

    companion object {
        const val ACTION_ACCEPT = "com.watchlinefix.action.ACCEPT"
        const val ACTION_DECLINE = "com.watchlinefix.action.DECLINE"
        const val EXTRA_CALL_TOKEN = "extra_call_token"

        @SuppressLint("MissingPermission")
        fun acceptCellularViaTelecom(context: Context): Boolean {
            if (!hasAnswerCallsPermission(context)) return false
            val telecom = context.getSystemService(TelecomManager::class.java) ?: return false
            return runCatching {
                @Suppress("DEPRECATION")
                telecom.acceptRingingCall()
                true
            }.getOrDefault(false)
        }

        @SuppressLint("MissingPermission")
        fun endCellularViaTelecom(context: Context): Boolean {
            if (!hasAnswerCallsPermission(context)) return false
            val telecom = context.getSystemService(TelecomManager::class.java) ?: return false
            return runCatching {
                @Suppress("DEPRECATION")
                telecom.endCall()
            }.getOrDefault(false)
        }

        fun hasAnswerCallsPermission(context: Context): Boolean {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ANSWER_PHONE_CALLS
            ) == PackageManager.PERMISSION_GRANTED
        }

        fun sendPendingIntentSafely(context: Context, pendingIntent: PendingIntent): Boolean {
            return runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val options = ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(
                            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                        )
                    pendingIntent.send(context, 0, null, null, null, null, options.toBundle())
                } else {
                    pendingIntent.send()
                }
                true
            }.getOrElse {
                runCatching {
                    pendingIntent.send()
                    true
                }.getOrDefault(false)
            }
        }
    }
}
