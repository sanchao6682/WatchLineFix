package com.watchlinefix.parser

import android.app.Notification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ParsersTest {

    @Test
    fun `LINE incoming voice call extracts caller name and action indices`() {
        val snapshot = NotificationSnapshot(
            key = "0|jp.naver.line.android|100|null|10200",
            packageName = LineNotificationParser.LINE_PACKAGE,
            channelId = "jp.naver.line.android.notification.VoipCall",
            category = Notification.CATEGORY_CALL,
            flags = Notification.FLAG_ONGOING_EVENT,
            title = "王小明",
            text = "語音通話來電",
            subText = null,
            bigText = null,
            conversationTitle = null,
            personNames = emptyList(),
            actionTitles = listOf("掛斷", "接聽")
        )

        val result = LineNotificationParser.parse(snapshot)
        assertTrue(result is LineCallParseResult.IncomingCall)
        val incoming = result as LineCallParseResult.IncomingCall
        assertEquals("王小明", incoming.callerName)
        assertEquals(false, incoming.isVideoCall)
        assertEquals(1, incoming.acceptActionIndex)
        assertEquals(0, incoming.declineActionIndex)
    }

    @Test
    fun `LINE normal chat message mentioning call is ignored`() {
        val snapshot = NotificationSnapshot(
            key = "0|jp.naver.line.android|101|null|10200",
            packageName = LineNotificationParser.LINE_PACKAGE,
            channelId = "jp.naver.line.android.notification.NewMessages",
            category = Notification.CATEGORY_MESSAGE,
            flags = 0,
            title = "王小明",
            text = "剛剛有看到你的來電嗎？",
            subText = null,
            bigText = null,
            conversationTitle = null,
            personNames = listOf("王小明"),
            actionTitles = listOf("回覆", "已讀")
        )

        val result = LineNotificationParser.parse(snapshot)
        assertEquals(LineCallParseResult.NotACall, result)
    }

    @Test
    fun `Samsung blank InCallUI ongoing notification is classified as BlankUnknownCall`() {
        val snapshot = NotificationSnapshot(
            key = "0|com.samsung.android.incallui|1|null|1000",
            packageName = "com.samsung.android.incallui",
            channelId = "Ongoing call",
            category = Notification.CATEGORY_CALL,
            flags = Notification.FLAG_ONGOING_EVENT,
            title = null,
            text = null,
            subText = null,
            bigText = null,
            conversationTitle = null,
            personNames = emptyList(),
            actionTitles = emptyList()
        )

        val result = InCallNotificationParser.parse(snapshot, isLineCallActive = true)
        assertEquals(InCallParseResult.BlankUnknownCall, result)
    }

    @Test
    fun `Real cellular incoming call is preserved with actions`() {
        val snapshot = NotificationSnapshot(
            key = "0|com.samsung.android.incallui|2|null|1000",
            packageName = "com.samsung.android.incallui",
            channelId = "Incoming call",
            category = Notification.CATEGORY_CALL,
            flags = Notification.FLAG_ONGOING_EVENT,
            title = "陳大華",
            text = "0912-345-678 來電",
            subText = null,
            bigText = null,
            conversationTitle = null,
            personNames = emptyList(),
            actionTitles = listOf("接聽", "拒接")
        )

        val result = InCallNotificationParser.parse(snapshot, isLineCallActive = false)
        assertTrue(result is InCallParseResult.RealCellularIncoming)
        val incoming = result as InCallParseResult.RealCellularIncoming
        assertEquals("陳大華", incoming.callerDisplay)
        assertEquals(0, incoming.acceptActionIndex)
        assertEquals(1, incoming.declineActionIndex)
    }

    @Test
    fun `LINE chat mentioning missed call is not misclassified as MissedCall`() {
        val snapshot = NotificationSnapshot(
            key = "0|jp.naver.line.android|102|null|10200",
            packageName = LineNotificationParser.LINE_PACKAGE,
            channelId = "jp.naver.line.android.notification.NewMessages",
            category = Notification.CATEGORY_MESSAGE,
            flags = 0,
            title = "王小明",
            text = "剛剛有看到你的未接來電嗎？",
            subText = null,
            bigText = null,
            conversationTitle = null,
            personNames = listOf("王小明"),
            actionTitles = listOf("回覆", "已讀")
        )

        val result = LineNotificationParser.parse(snapshot)
        assertEquals(LineCallParseResult.NotACall, result)
    }

    @Test
    fun `LINE exact missed call text is classified as MissedCall`() {
        val snapshot = NotificationSnapshot(
            key = "0|jp.naver.line.android|103|null|10200",
            packageName = LineNotificationParser.LINE_PACKAGE,
            channelId = "jp.naver.line.android.notification.NewMessages",
            category = Notification.CATEGORY_MESSAGE,
            flags = 0,
            title = "王小明",
            text = "未接來電",
            subText = null,
            bigText = null,
            conversationTitle = null,
            personNames = listOf("王小明"),
            actionTitles = emptyList()
        )

        val result = LineNotificationParser.parse(snapshot)
        assertTrue(result is LineCallParseResult.MissedCall)
        assertEquals("王小明", (result as LineCallParseResult.MissedCall).callerName)
    }

    @Test
    fun `Send message action does not falsely match end keyword as decline`() {
        val snapshot = NotificationSnapshot(
            key = "0|com.samsung.android.incallui|3|null|1000",
            packageName = "com.samsung.android.incallui",
            channelId = "Incoming call",
            category = Notification.CATEGORY_CALL,
            flags = Notification.FLAG_ONGOING_EVENT,
            title = "Alex",
            text = "Incoming call",
            subText = null,
            bigText = null,
            conversationTitle = null,
            personNames = emptyList(),
            actionTitles = listOf("", "Send message", "Answer", "Decline")
        )

        val result = InCallNotificationParser.parse(snapshot, isLineCallActive = false)
        assertTrue(result is InCallParseResult.RealCellularIncoming)
        val incoming = result as InCallParseResult.RealCellularIncoming
        assertEquals(2, incoming.acceptActionIndex)
        assertEquals(3, incoming.declineActionIndex)
    }

    @Test
    fun `Missed cellular call with generic header extracts caller from text`() {
        val snapshot = NotificationSnapshot(
            key = "0|com.samsung.android.dialer|9|null|1000",
            packageName = "com.samsung.android.dialer",
            channelId = "Missed call",
            category = Notification.CATEGORY_MISSED_CALL,
            flags = 0,
            title = "未接來電",
            text = "陳大華",
            subText = null,
            bigText = null,
            conversationTitle = null,
            personNames = emptyList(),
            actionTitles = listOf("回撥", "傳送訊息")
        )

        val result = InCallNotificationParser.parse(snapshot, isLineCallActive = false)
        assertTrue(result is InCallParseResult.RealMissedCall)
        val missed = result as InCallParseResult.RealMissedCall
        assertEquals("陳大華", missed.callerDisplay)
        assertEquals("未接來電", missed.subtitle)
    }

    @Test
    fun `Initial InCallUI notification without accept action is treated as incoming when telephony is ringing`() {
        val snapshot = NotificationSnapshot(
            key = "0|com.samsung.android.incallui|1|null|1001",
            packageName = "com.samsung.android.incallui",
            channelId = "Ongoing_call",
            category = Notification.CATEGORY_CALL,
            flags = Notification.FLAG_ONGOING_EVENT,
            title = "鄭鈞瑋",
            text = "0912-345-678",
            subText = null,
            bigText = null,
            conversationTitle = null,
            personNames = emptyList(),
            actionTitles = listOf("掛斷")
        )

        val result = InCallNotificationParser.parse(
            snapshot = snapshot,
            isLineCallActive = false,
            isTelephonyRinging = true
        )
        assertTrue(result is InCallParseResult.RealCellularIncoming)
        val incoming = result as InCallParseResult.RealCellularIncoming
        assertEquals("鄭鈞瑋", incoming.callerDisplay)
        assertEquals(0, incoming.declineActionIndex)
    }
}
