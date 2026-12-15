package com.watchlinefix.parser

import android.app.Notification

sealed interface LineCallParseResult {
    data object NotACall : LineCallParseResult

    data class IncomingCall(
        val callerName: String,
        val isVideoCall: Boolean,
        val acceptActionIndex: Int?,
        val declineActionIndex: Int?
    ) : LineCallParseResult

    data class OngoingCall(
        val callerName: String,
        val hangupActionIndex: Int?
    ) : LineCallParseResult

    data class MissedCall(
        val callerName: String
    ) : LineCallParseResult
}

object LineNotificationParser {
    const val LINE_PACKAGE = "jp.naver.line.android"

    private val genericLabels = setOf(
        "line",
        "語音通話",
        "視訊通話",
        "語音通話來電",
        "視訊通話來電",
        "來電",
        "語音來電",
        "視訊來電",
        "未接來電",
        "未接通話",
        "未接語音通話",
        "未接視訊通話",
        "通話中",
        "voice call",
        "video call",
        "incoming call",
        "incoming voice call",
        "incoming video call",
        "missed call",
        "missed voice call",
        "missed video call",
        "不在着信",
        "line call"
    )

    private val acceptKeywords = listOf("接聽", "語音接聽", "視訊接聽", "answer", "accept", "応答", "通話を開始")
    private val declineKeywords = listOf("掛斷", "拒絕", "拒接", "結束", "decline", "reject", "hang up", "end call", "end", "拒否", "終了")
    private val missedKeywords = listOf("未接來電", "未接語音通話", "未接視訊通話", "missed call", "missed voice call", "missed video call", "不在着信", "未接通話")
    private val exactMissedChatTexts = setOf(
        "未接來電",
        "未接通話",
        "未接語音通話",
        "未接視訊通話",
        "您有未接來電",
        "missed call",
        "missed voice call",
        "missed video call",
        "you missed a call",
        "不在着信"
    )
    private val ongoingKeywords = listOf("通話中", "ongoing call", "in call", "通話時間", "return to call", "通話に戻る", "返回通話")
    private val ringingKeywords = listOf("來電", "語音通話", "視訊通話", "incoming", "calling", "ringing", "着信", "邀請通話", "撥打")
    private val videoKeywords = listOf("視訊", "video", "ビデオ")
    private val callChannelKeywords = listOf("call", "voip", "ring", "通話", "來電")

    fun parse(snapshot: NotificationSnapshot): LineCallParseResult {
        if (snapshot.packageName != LINE_PACKAGE) return LineCallParseResult.NotACall

        val combinedText = listOfNotNull(snapshot.title, snapshot.text, snapshot.subText, snapshot.bigText)
            .joinToString(" ")
            .lowercase()
        val channelLower = snapshot.channelId.orEmpty().lowercase()

        val acceptIndex = findActionIndex(snapshot.actionTitles, acceptKeywords)
        val declineIndex = findActionIndex(snapshot.actionTitles, declineKeywords)

        val isCallCategory = snapshot.category == Notification.CATEGORY_CALL
        val isMissedCategory = snapshot.category == Notification.CATEGORY_MISSED_CALL
        val isCallChannel = callChannelKeywords.any { channelLower.contains(it) }
        val hasCallActions = acceptIndex != null || declineIndex != null
        val hasRingingText = ringingKeywords.any { combinedText.contains(it) }
        val hasOngoingText = ongoingKeywords.any { combinedText.contains(it) }

        val textLower = snapshot.text?.trim()?.lowercase().orEmpty()
        val bigTextLower = snapshot.bigText?.trim()?.lowercase().orEmpty()
        val isExactMissedMessage = textLower in exactMissedChatTexts || bigTextLower in exactMissedChatTexts
        val isMissed = isMissedCategory ||
            ((isCallCategory || isCallChannel) && missedKeywords.any { combinedText.contains(it) }) ||
            isExactMissedMessage
        if (isMissed) {
            return LineCallParseResult.MissedCall(extractCallerName(snapshot))
        }

        // 一般聊天訊息可能包含「來電」字樣，但不會同時有 call category / call channel / 通話動作
        if (!isCallCategory && !isCallChannel && !hasCallActions) {
            return LineCallParseResult.NotACall
        }

        val callerName = extractCallerName(snapshot)

        // 若有接聽按鈕，或非 ongoing 且符合響鈴特徵，則判為來電響鈴
        val looksIncoming = acceptIndex != null ||
            (isCallCategory && !hasOngoingText && (hasRingingText || declineIndex != null)) ||
            (hasRingingText && !hasOngoingText)

        if (looksIncoming) {
            val isVideo = videoKeywords.any { combinedText.contains(it) }
            return LineCallParseResult.IncomingCall(
                callerName = callerName,
                isVideoCall = isVideo,
                acceptActionIndex = acceptIndex,
                declineActionIndex = declineIndex
            )
        }

        if (hasOngoingText || (snapshot.isOngoing && (isCallCategory || isCallChannel || declineIndex != null))) {
            return LineCallParseResult.OngoingCall(
                callerName = callerName,
                hangupActionIndex = declineIndex
            )
        }

        return LineCallParseResult.NotACall
    }

    private fun extractCallerName(snapshot: NotificationSnapshot): String {
        val candidates = buildList {
            addAll(snapshot.personNames)
            snapshot.title?.let(::add)
            snapshot.conversationTitle?.let(::add)
            snapshot.text?.let(::add)
        }
        return candidates.firstOrNull { candidate ->
            val trimmed = candidate.trim()
            trimmed.isNotBlank() && trimmed.lowercase() !in genericLabels
        }?.trim() ?: "LINE 聯絡人"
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
