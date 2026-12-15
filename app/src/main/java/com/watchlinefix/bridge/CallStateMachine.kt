package com.watchlinefix.bridge

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface ActiveCallStatus {
    data object Idle : ActiveCallStatus
    data class LineRinging(val callerName: String, val isVideo: Boolean) : ActiveCallStatus
    data class LineOngoing(val callerName: String) : ActiveCallStatus
    data class CellularRinging(val callerDisplay: String, val number: String?) : ActiveCallStatus
    data class CellularOngoing(val callerDisplay: String) : ActiveCallStatus
}

object CallStateMachine {
    private const val LINE_GRACE_WINDOW_MS = 4_000L
    private val lock = Any()

    private var activeLineKey: String? = null
    private var lastLineEventMs: Long = 0L

    private var activeCellularKey: String? = null
    private var lastScreenedNumber: String? = null
    private var lastScreenedName: String? = null
    private var lastScreenedMs: Long = 0L
    private var telephonyRinging: Boolean = false
    private var telephonyRingingMs: Long = 0L
    private var answeredFromWatchMs: Long = 0L

    private val _status = MutableStateFlow<ActiveCallStatus>(ActiveCallStatus.Idle)
    val status: StateFlow<ActiveCallStatus> = _status.asStateFlow()

    private val _listenerConnected = MutableStateFlow(false)
    val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()

    fun setListenerConnected(connected: Boolean) {
        _listenerConnected.value = connected
    }

    fun isLineCallActiveOrRecent(nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        activeLineKey != null || (nowMs - lastLineEventMs) in 0..LINE_GRACE_WINDOW_MS
    }

    fun isCellularRinging(): Boolean = synchronized(lock) {
        _status.value is ActiveCallStatus.CellularRinging
    }

    fun onTelephonyRinging() = synchronized(lock) {
        telephonyRinging = true
        telephonyRingingMs = System.currentTimeMillis()
    }

    fun clearTelephonyRinging() = synchronized(lock) {
        telephonyRinging = false
    }

    fun isTelephonyRinging(nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        telephonyRinging && (nowMs - telephonyRingingMs) in 0..45_000L
    }

    fun markAnsweredFromWatch() = synchronized(lock) {
        answeredFromWatchMs = System.currentTimeMillis()
    }

    fun wasRecentlyAnsweredFromWatch(nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        (nowMs - answeredFromWatchMs) in 0..10_000L
    }

    /**
     * 回傳 true 表示這是一通新的 LINE 來電響鈴（非同一通來電的通知刷新）。
     */
    fun onLineIncoming(key: String, callerName: String, isVideo: Boolean): Boolean = synchronized(lock) {
        val current = _status.value
        val isNew = !(activeLineKey == key && current is ActiveCallStatus.LineRinging)
        activeLineKey = key
        lastLineEventMs = System.currentTimeMillis()
        _status.value = ActiveCallStatus.LineRinging(callerName, isVideo)
        isNew
    }

    /**
     * 回傳 true 表示剛進入通話中狀態（非同一通通話中通知的每秒計時刷新）。
     */
    fun onLineOngoing(key: String, callerName: String): Boolean = synchronized(lock) {
        val current = _status.value
        val isNew = !(activeLineKey == key && current is ActiveCallStatus.LineOngoing)
        activeLineKey = key
        lastLineEventMs = System.currentTimeMillis()
        _status.value = ActiveCallStatus.LineOngoing(callerName)
        isNew
    }

    fun onLineEnded(key: String?): Boolean = synchronized(lock) {
        if (key == null || activeLineKey == key) {
            val wasActive = activeLineKey != null
            activeLineKey = null
            lastLineEventMs = System.currentTimeMillis()
            if (_status.value is ActiveCallStatus.LineRinging || _status.value is ActiveCallStatus.LineOngoing) {
                _status.value = ActiveCallStatus.Idle
            }
            return wasActive
        }
        return false
    }

    fun onCellularScreened(number: String?, resolvedName: String?) = synchronized(lock) {
        lastScreenedNumber = number
        lastScreenedName = resolvedName
        lastScreenedMs = System.currentTimeMillis()
        val display = resolvedName ?: number ?: "一般電信來電"
        _status.value = ActiveCallStatus.CellularRinging(display, number)
    }

    fun getRecentScreenedInfo(nowMs: Long = System.currentTimeMillis()): Pair<String?, String?> = synchronized(lock) {
        if (nowMs - lastScreenedMs <= 15_000L) {
            lastScreenedName to lastScreenedNumber
        } else {
            null to null
        }
    }

    /**
     * 回傳 true 表示這是新開始的電信來電響鈴（先前尚未由 CallScreening 或通知觸發響鈴）。
     */
    fun onCellularIncomingFromNotification(key: String, callerDisplay: String, subtitle: String?): Boolean = synchronized(lock) {
        val wasAlreadyRinging = _status.value is ActiveCallStatus.CellularRinging
        activeCellularKey = key
        _status.value = ActiveCallStatus.CellularRinging(callerDisplay, subtitle ?: lastScreenedNumber)
        !wasAlreadyRinging
    }

    fun onCellularOngoing(key: String?, callerDisplay: String? = null) = synchronized(lock) {
        telephonyRinging = false
        if (key != null) {
            activeCellularKey = key
        }
        val display = callerDisplay
            ?: (_status.value as? ActiveCallStatus.CellularRinging)?.callerDisplay
            ?: (_status.value as? ActiveCallStatus.CellularOngoing)?.callerDisplay
            ?: "一般電信通話"
        _status.value = ActiveCallStatus.CellularOngoing(display)
    }

    /**
     * 回傳前一個狀態是否為未接聽的響鈴狀態（若是，模式 A 可補發未接來電提醒）。
     */
    fun onCellularEnded(key: String?): ActiveCallStatus.CellularRinging? = synchronized(lock) {
        if (key != null && activeCellularKey != null && activeCellularKey != key) {
            return null
        }
        telephonyRinging = false
        val previous = _status.value as? ActiveCallStatus.CellularRinging
        activeCellularKey = null
        if (_status.value is ActiveCallStatus.CellularRinging || _status.value is ActiveCallStatus.CellularOngoing) {
            _status.value = ActiveCallStatus.Idle
        }
        return previous
    }

    fun reset() = synchronized(lock) {
        activeLineKey = null
        activeCellularKey = null
        lastLineEventMs = 0L
        lastScreenedNumber = null
        lastScreenedName = null
        lastScreenedMs = 0L
        telephonyRinging = false
        telephonyRingingMs = 0L
        answeredFromWatchMs = 0L
        _status.value = ActiveCallStatus.Idle
    }
}
