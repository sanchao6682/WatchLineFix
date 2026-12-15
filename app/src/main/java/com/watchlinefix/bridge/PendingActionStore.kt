package com.watchlinefix.bridge

import android.app.PendingIntent
import java.util.concurrent.ConcurrentHashMap

enum class CallOrigin {
    CELLULAR,
    LINE
}

data class CachedCallActions(
    val token: String,
    val origin: CallOrigin,
    val callerName: String,
    val acceptIntent: PendingIntent?,
    val declineIntent: PendingIntent?,
    val contentIntent: PendingIntent?
)

object PendingActionStore {
    private val map = ConcurrentHashMap<String, CachedCallActions>()

    fun put(actions: CachedCallActions) {
        map[actions.token] = actions
    }

    fun get(token: String): CachedCallActions? = map[token]

    fun getLatestByOrigin(origin: CallOrigin): CachedCallActions? =
        map.values.firstOrNull { it.origin == origin }

    fun remove(token: String) {
        map.remove(token)
    }

    fun removeByOrigin(origin: CallOrigin) {
        map.entries.removeIf { it.value.origin == origin }
    }

    fun clear() {
        map.clear()
    }
}
