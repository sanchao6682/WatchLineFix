package com.watchlinefix.diagnostics

import android.util.Log
import com.watchlinefix.BuildConfig
import com.watchlinefix.config.AppPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CallEventRecord(
    val id: Long,
    val timestampMs: Long,
    val source: String,
    val event: String,
    val packageName: String,
    val summary: String,
    val details: String
)

object CallEventLogger {
    private const val MAX_RECORDS = 40
    private val lock = Any()
    private var nextId = 1L
    private val buffer = ArrayDeque<CallEventRecord>(MAX_RECORDS)
    private val _records = MutableStateFlow<List<CallEventRecord>>(emptyList())
    val records: StateFlow<List<CallEventRecord>> = _records.asStateFlow()

    fun log(
        source: String,
        event: String,
        packageName: String,
        summary: String,
        details: String = ""
    ) {
        synchronized(lock) {
            val record = CallEventRecord(
                id = nextId++,
                timestampMs = System.currentTimeMillis(),
                source = source,
                event = event,
                packageName = packageName,
                summary = summary,
                details = details
            )
            if (buffer.size >= MAX_RECORDS) {
                buffer.removeLast()
            }
            buffer.addFirst(record)
            _records.value = buffer.toList()
        }
        if (BuildConfig.DEBUG || AppPreferences.settings.value.verboseDiagnostics) {
            runCatching {
                val msg = if (details.isNotBlank()) "[$source] $event ($packageName): $summary | $details"
                else "[$source] $event ($packageName): $summary"
                Log.i("WatchLineFix", msg)
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _records.value = emptyList()
        }
    }

    fun exportText(redactSensitive: Boolean = false): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val snapshot = _records.value
        if (snapshot.isEmpty()) {
            return "WatchLineFix Diagnostics: 目前尚無紀錄。"
        }
        return buildString {
            appendLine("=== WatchLineFix 除錯紀錄（共 ${snapshot.size} 筆） ===")
            snapshot.forEach { rec ->
                val ts = formatter.format(Date(rec.timestampMs))
                val summary = if (redactSensitive) redact(rec.summary) else rec.summary
                val details = if (redactSensitive) redact(rec.details) else rec.details
                appendLine("[$ts] [${rec.source}] ${rec.event} (${rec.packageName})")
                appendLine("  摘要: $summary")
                if (details.isNotBlank()) {
                    appendLine("  細節: $details")
                }
            }
        }
    }

    internal fun redact(input: String): String {
        return input
            // 遮蔽含國際碼、空格或連字號的電話號碼（至少 6 個數字）
            .replace(Regex("""(?<!\w)\+?\d[\d\s\-()]{5,}\d(?!\w)"""), "***NUMBER***")
            .replace(Regex("""\b\d{4,}\b"""), "***NUMBER***")
            .replace(Regex("""caller=([^,|(\r\n]+)"""), "caller=***")
            .replace(Regex("""title=([^,|\r\n]+)"""), "title=***")
            .replace(Regex("""text=([^,|\r\n]+)"""), "text=***")
            .replace(Regex("""subtitle=([^,|\r\n]+)"""), "subtitle=***")
            .replace(Regex("""conv=([^,|\r\n]+)"""), "conv=***")
            .replace(Regex("""persons=\[[^\]]*]"""), "persons=[***]")
            .replace(Regex("""resolvedContact=([^,|\r\n]+)"""), "resolvedContact=***")
            .replace(Regex("""number=([^,|\r\n]+)"""), "number=***")
    }
}
