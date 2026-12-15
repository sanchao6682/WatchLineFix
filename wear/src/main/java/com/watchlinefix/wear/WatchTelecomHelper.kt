package com.watchlinefix.wear

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telecom.TelecomManager
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * 直接在 Galaxy Watch 端操作 Wear OS 本機 TelecomManager（HfpClientConnectionService）：
 * 由手錶主動送出標準藍牙 HFP 接聽（ATA）／掛斷（CHUP），讓手機端系統自動將通話聲音與麥克風路由至手錶！
 */
object WatchTelecomHelper {
    private const val TAG = "WatchLineFixWear"

    fun hasCallPermissions(context: Context): Boolean {
        val answer = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ANSWER_PHONE_CALLS
        ) == PackageManager.PERMISSION_GRANTED
        val state = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        return answer && state
    }

    @SuppressLint("MissingPermission")
    fun answerViaWatchHfp(context: Context): Boolean {
        if (!hasCallPermissions(context)) {
            Log.w(TAG, "answerViaWatchHfp skipped: missing ANSWER_PHONE_CALLS / READ_PHONE_STATE")
            return false
        }
        val telecom = context.getSystemService(TelecomManager::class.java) ?: return false
        val inCall = runCatching { telecom.isInCall }.getOrDefault(false)
        Log.i(TAG, "answerViaWatchHfp: watch telecom.isInCall=$inCall")
        if (!inCall) return false

        return runCatching {
            @Suppress("DEPRECATION")
            telecom.acceptRingingCall()
            Log.i(TAG, "answerViaWatchHfp: acceptRingingCall() invoked via Watch HFP!")
            true
        }.onFailure { err ->
            Log.e(TAG, "answerViaWatchHfp failed: ${err.message}")
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun isWatchInCall(context: Context): Boolean {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_PHONE_STATE
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val telecom = context.getSystemService(TelecomManager::class.java) ?: return false
        return runCatching { telecom.isInCall }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun showNativeInCallScreen(context: Context): Boolean {
        if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_PHONE_STATE
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val telecom = context.getSystemService(TelecomManager::class.java) ?: return false
        return runCatching {
            telecom.showInCallScreen(false)
            Log.i(TAG, "showNativeInCallScreen: opened native Watch InCall UI")
            true
        }.onFailure { err ->
            Log.w(TAG, "showNativeInCallScreen failed: ${err.message}")
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun endViaWatchHfp(context: Context): Boolean {
        if (!hasCallPermissions(context)) return false
        val telecom = context.getSystemService(TelecomManager::class.java) ?: return false
        val inCall = runCatching { telecom.isInCall }.getOrDefault(false)
        if (!inCall) return false

        return runCatching {
            @Suppress("DEPRECATION")
            val ok = telecom.endCall()
            Log.i(TAG, "endViaWatchHfp: endCall() -> $ok")
            ok
        }.onFailure { err ->
            Log.e(TAG, "endViaWatchHfp failed: ${err.message}")
        }.getOrDefault(false)
    }
}
