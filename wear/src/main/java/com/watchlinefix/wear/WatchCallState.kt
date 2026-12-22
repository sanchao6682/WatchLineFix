package com.watchlinefix.wear

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface WatchCallUiState {
    data object Idle : WatchCallUiState

    data class Ringing(
        val token: String,
        val origin: String,
        val callerName: String,
        val subtitle: String,
        val isVideo: Boolean,
        val canAccept: Boolean,
        val canDecline: Boolean,
        val avatar: Bitmap? = null
    ) : WatchCallUiState

    data class Answering(
        val token: String,
        val origin: String,
        val callerName: String,
        val avatar: Bitmap? = null
    ) : WatchCallUiState

    data class Ongoing(
        val token: String,
        val origin: String,
        val callerName: String,
        val startedAtMs: Long,
        val canHangup: Boolean,
        val avatar: Bitmap? = null,
        val hasBtHeadset: Boolean = false,
        val btHeadsetName: String = "",
        val audioStatusHint: String? = null,
        val answeredOnWatch: Boolean = false
    ) : WatchCallUiState
}

object WatchCallState {
    private val _state = MutableStateFlow<WatchCallUiState>(WatchCallUiState.Idle)
    val state: StateFlow<WatchCallUiState> = _state.asStateFlow()

    private val _lastPongMs = MutableStateFlow(0L)
    val lastPongMs: StateFlow<Long> = _lastPongMs.asStateFlow()

    // 保留最近 15 秒同聯絡人的頭像快取，避免響鈴→通話切換時頭像閃爍或消失
    private var cachedAvatarCaller: String? = null
    private var cachedAvatarBitmap: Bitmap? = null
    private var cachedAvatarSavedMs: Long = 0L

    // 若使用者主動往右滑離開或點「切回手機」，該通通話不再強制拉回前景
    @Volatile
    private var userDismissedToken: String? = null

    // 記錄此通通話是否由手錶點擊「接聽」（用來區分「手錶接聽」與「手機端接聽」）
    @Volatile
    private var answeredOnWatchToken: String? = null

    fun markUserDismissed(token: String?) {
        userDismissedToken = token ?: currentToken() ?: "__current__"
    }

    fun clearUserDismissed() {
        userDismissedToken = null
    }

    fun isUserDismissed(token: String? = null): Boolean {
        val dismissed = userDismissedToken ?: return false
        if (dismissed == "__current__") return true
        val target = token ?: currentToken() ?: return true
        return dismissed == target
    }

    fun currentToken(): String? = when (val cur = _state.value) {
        is WatchCallUiState.Ringing -> cur.token
        is WatchCallUiState.Answering -> cur.token
        is WatchCallUiState.Ongoing -> cur.token
        WatchCallUiState.Idle -> null
    }

    fun onIncoming(
        token: String,
        origin: String,
        callerName: String,
        subtitle: String,
        isVideo: Boolean,
        canAccept: Boolean,
        canDecline: Boolean
    ) {
        userDismissedToken = null
        answeredOnWatchToken = null
        val restoredAvatar = lookupRecentAvatar(callerName)
        _state.value = WatchCallUiState.Ringing(
            token = token,
            origin = origin,
            callerName = callerName,
            subtitle = subtitle,
            isVideo = isVideo,
            canAccept = canAccept,
            canDecline = canDecline,
            avatar = restoredAvatar
        )
    }

    fun onAvatar(bitmap: Bitmap) {
        val caller = currentCallerName()
        if (!caller.isNullOrBlank()) {
            cachedAvatarCaller = caller
            cachedAvatarBitmap = bitmap
            cachedAvatarSavedMs = System.currentTimeMillis()
        }
        _state.value = when (val cur = _state.value) {
            is WatchCallUiState.Ringing -> cur.copy(avatar = bitmap)
            is WatchCallUiState.Answering -> cur.copy(avatar = bitmap)
            is WatchCallUiState.Ongoing -> cur.copy(avatar = bitmap)
            WatchCallUiState.Idle -> cur
        }
    }

    fun onAnswering(token: String, origin: String, callerName: String) {
        answeredOnWatchToken = token
        _state.value = WatchCallUiState.Answering(
            token = token,
            origin = origin,
            callerName = callerName,
            avatar = currentAvatar() ?: lookupRecentAvatar(callerName)
        )
    }

    fun onOngoing(
        token: String,
        origin: String,
        callerName: String,
        startedAtMs: Long,
        canHangup: Boolean,
        hasBtHeadset: Boolean = false,
        btHeadsetName: String = ""
    ) {
        val fromWatch = answeredOnWatchToken != null &&
            (answeredOnWatchToken == token || _state.value is WatchCallUiState.Answering)
        _state.value = WatchCallUiState.Ongoing(
            token = token,
            origin = origin,
            callerName = callerName,
            startedAtMs = startedAtMs,
            canHangup = canHangup,
            avatar = currentAvatar() ?: lookupRecentAvatar(callerName),
            hasBtHeadset = hasBtHeadset,
            btHeadsetName = btHeadsetName,
            answeredOnWatch = fromWatch
        )
    }

    fun onAudioState(hasBtHeadset: Boolean, btHeadsetName: String) {
        val cur = _state.value
        if (cur is WatchCallUiState.Ongoing) {
            _state.value = cur.copy(
                hasBtHeadset = hasBtHeadset,
                btHeadsetName = btHeadsetName
            )
        }
    }

    fun onAudioStatusHint(hint: String) {
        val cur = _state.value
        if (cur is WatchCallUiState.Ongoing) {
            _state.value = cur.copy(audioStatusHint = hint)
        }
    }

    fun onEnded() {
        userDismissedToken = null
        answeredOnWatchToken = null
        _state.value = WatchCallUiState.Idle
    }

    fun onPongReceived() {
        _lastPongMs.value = System.currentTimeMillis()
    }

    private fun lookupRecentAvatar(callerName: String): Bitmap? {
        val fresh = (System.currentTimeMillis() - cachedAvatarSavedMs) in 0..15_000L
        return if (fresh && cachedAvatarCaller == callerName) cachedAvatarBitmap else null
    }

    private fun currentAvatar(): Bitmap? = when (val cur = _state.value) {
        is WatchCallUiState.Ringing -> cur.avatar
        is WatchCallUiState.Answering -> cur.avatar
        is WatchCallUiState.Ongoing -> cur.avatar
        WatchCallUiState.Idle -> null
    }

    private fun currentCallerName(): String? = when (val cur = _state.value) {
        is WatchCallUiState.Ringing -> cur.callerName
        is WatchCallUiState.Answering -> cur.callerName
        is WatchCallUiState.Ongoing -> cur.callerName
        WatchCallUiState.Idle -> null
    }
}
