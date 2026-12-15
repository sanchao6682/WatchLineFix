package com.watchlinefix.parser

import android.app.Notification

sealed interface InCallParseResult {
    data object NotRelevant : InCallParseResult

    /**
     * 對應 ADB 除錯紀錄中的空白 Samsung InCallUI 通知：
     * android.title=null, android.text=null, flags=ONGOING_EVENT, category=call
     */
    data object BlankUnknownCall : InCallParseResult

    data class RealCellularIncoming(
        val callerDisplay: String,
        val subtitle: String?,
        val acceptActionIndex: Int?,
        val declineActionIndex: Int?
    ) : InCallParseResult

    data class RealCellularOngoing(
        val callerDisplay: String,
        val hangupActionIndex: Int?
    ) : InCallParseResult

    data class RealMissedCall(
        val callerDisplay: String,
        val subtitle: String?
    ) : InCallParseResult
}

object InCallNotificationParser {
    val DIALER_PACKAGES = setOf(
        "com.samsung.android.incallui",
        "com.samsung.android.dialer",
        "com.google.android.dialer",
        "com.android.server.telecom",
        "com.android.dialer"
    )

    private val unknownLabels = setOf("unknown", "未知", "未知號碼", "未知來電", "private number")
    private val genericMissedHeaders = setOf("未接來電", "未接通話", "missed call", "missed calls", "不在着信")
    private val acceptKeywords = listOf("接聽", "answer", "accept", "応答")
    private val declineKeywords = listOf("掛斷", "拒絕", "拒接", "結束", "decline", "reject", "hang up", "end call", "end", "dismiss")
    private val missedKeywords = listOf("未接來電", "missed call", "未接", "不在着信")
    private val incomingKeywords = listOf("來電", "incoming call", "響鈴", "ringing")
    private val ongoingKeywords = listOf("通話中", "ongoing call", "in call", "dialing", "撥號中", "00:")

    fun parse(
        snapshot: NotificationSnapshot,
        isLineCallActive: Boolean,
        isTelephonyRinging: Boolean = false
    ): InCallParseResult {
        if (snapshot.packageName !in DIALER_PACKAGES) return InCallParseResult.NotRelevant

        val title = snapshot.title?.trim().orEmpty()
        val text = snapshot.text?.trim().orEmpty()
        val subText = snapshot.subText?.trim().orEmpty()
        val combined = "$title $text $subText".lowercase()

        // 1. 偵測未接來電
        if (snapshot.category == Notification.CATEGORY_MISSED_CALL ||
            missedKeywords.any { combined.contains(it) }
        ) {
            val titleIsGenericMissed = title.lowercase() in genericMissedHeaders ||
                Regex("""^\d+\s*(通未接來電|missed calls?)$""", RegexOption.IGNORE_CASE).matches(title)
            val display = snapshot.personNames.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: title.takeIf { it.isNotBlank() && !titleIsGenericMissed }
                ?: text.takeIf { it.isNotBlank() }
                ?: title.ifBlank { "未知聯絡人" }
            val sub = when {
                titleIsGenericMissed && title.isNotBlank() && title != display -> title
                text.isNotBlank() && text != display -> text
                subText.isNotBlank() && subText != display -> subText
                else -> null
            }
            return InCallParseResult.RealMissedCall(callerDisplay = display, subtitle = sub)
        }

        // 2. 偵測案發特徵：title & text 皆空白（或 LINE 響鈴期間的 Unknown 系統通話通知）
        val isBlank = title.isBlank() && text.isBlank() && snapshot.personNames.isEmpty()
        val isUnknownDuringLine = isLineCallActive &&
            (isBlank || title.lowercase() in unknownLabels || text.lowercase() in unknownLabels)
        if (isBlank || isUnknownDuringLine) {
            return InCallParseResult.BlankUnknownCall
        }

        val acceptIndex = findActionIndex(snapshot.actionTitles, acceptKeywords)
        val declineIndex = findActionIndex(snapshot.actionTitles, declineKeywords)

        val callerDisplay = snapshot.personNames.firstOrNull()
            ?: title.takeIf { it.isNotBlank() }
            ?: text
        val subtitle = text.takeIf { it.isNotBlank() && it != callerDisplay }
            ?: subText.takeIf { it.isNotBlank() && it != callerDisplay }

        val hasOngoingCue = ongoingKeywords.any { combined.contains(it) }
        val looksIncoming = acceptIndex != null ||
            (incomingKeywords.any { combined.contains(it) } && !hasOngoingCue) ||
            (isTelephonyRinging && !hasOngoingCue && (snapshot.category == Notification.CATEGORY_CALL || snapshot.isOngoing))

        if (looksIncoming) {
            return InCallParseResult.RealCellularIncoming(
                callerDisplay = callerDisplay,
                subtitle = subtitle,
                acceptActionIndex = acceptIndex,
                declineActionIndex = declineIndex
            )
        }

        if (snapshot.category == Notification.CATEGORY_CALL || snapshot.isOngoing || ongoingKeywords.any { combined.contains(it) }) {
            return InCallParseResult.RealCellularOngoing(
                callerDisplay = callerDisplay,
                hangupActionIndex = declineIndex
            )
        }

        return InCallParseResult.NotRelevant
    }

    private fun findActionIndex(actions: List<String>, keywords: List<String>): Int? {
        return actions.indexOfFirst { action ->
            val lower = action.lowercase().trim()
            if (lower.isBlank()) return@indexOfFirst false
            keywords.any { kw -> matchesActionKeyword(lower, kw) }
        }.takeIf { it >= 0 }
    }

    private fun matchesActionKeyword(actionLower: String, keyword: String): Boolean {
        val isAsciiWord = keyword.all { it in 'a'..'z' || it == ' ' }
        return if (isAsciiWord) {
            Regex("""\b${Regex.escape(keyword)}\b""").containsMatchIn(actionLower)
        } else {
            actionLower.contains(keyword)
        }
    }
}
