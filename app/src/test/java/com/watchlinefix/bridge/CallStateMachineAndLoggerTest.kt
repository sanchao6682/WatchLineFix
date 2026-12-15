package com.watchlinefix.bridge

import com.watchlinefix.diagnostics.CallEventLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CallStateMachineAndLoggerTest {

    @Before
    fun setUp() {
        CallStateMachine.reset()
        CallEventLogger.clear()
    }

    @Test
    fun `duplicate LINE incoming updates with same key return false after first ring`() {
        val first = CallStateMachine.onLineIncoming("line_key_1", "王小明", isVideo = false)
        val second = CallStateMachine.onLineIncoming("line_key_1", "王小明", isVideo = false)
        val nextCall = CallStateMachine.onLineIncoming("line_key_2", "林小華", isVideo = true)

        assertTrue(first)
        assertFalse(second)
        assertTrue(nextCall)
    }

    @Test
    fun `cellular screening followed by incallui notification marks notification as update`() {
        CallStateMachine.onCellularScreened("0912345678", "陳大華")
        val isNewFromNotif = CallStateMachine.onCellularIncomingFromNotification(
            key = "incall_key_1",
            callerDisplay = "陳大華",
            subtitle = "0912345678"
        )

        assertFalse(isNewFromNotif)
        assertTrue(CallStateMachine.isCellularRinging())

        val ended = CallStateMachine.onCellularEnded(null)
        assertNotNull(ended)
        assertEquals(ActiveCallStatus.Idle, CallStateMachine.status.value)
    }

    @Test
    fun `diagnostics redaction masks phone numbers and contact metadata`() {
        val raw = "偵測到 LINE 來電：caller=王小明 (video=false), number=+886 912-345-678, " +
            "resolvedContact=王小明, title=王小明, text=0912-345-678 來電, persons=[王小明], conv=家人群組"
        val redacted = CallEventLogger.redact(raw)

        assertFalse(redacted.contains("王小明"))
        assertFalse(redacted.contains("0912"))
        assertFalse(redacted.contains("345-678"))
        assertFalse(redacted.contains("家人群組"))
        assertTrue(redacted.contains("(video=false)"))
        assertTrue(redacted.contains("persons=[***]"))
    }
}
