package cn.zenoxs.tslmod.client

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ChatAlertSummaryTest {
    @Test fun `pill follows the scaled top of the chat and stays on screen`() {
        assertEquals(184, ChatAlertSummary.top(240, 0, 9, 1.0, 13))
        assertEquals(161, ChatAlertSummary.top(240, 5, 9, .5, 13))
        assertEquals(2, ChatAlertSummary.top(240, 20, 12, 1.0, 13))
    }

    @Test fun `no count draws nothing and positive counts remain independent`() {
        assertEquals(emptyList<String>(), ChatAlertSummary.labels(0, -1))
        assertEquals(listOf("私聊 +2"), ChatAlertSummary.labels(2, 0))
        assertEquals(listOf("@你 +3"), ChatAlertSummary.labels(0, 3))
        assertEquals(listOf("私聊 +99+", "@你 +99"), ChatAlertSummary.labels(Int.MAX_VALUE, 99))
    }
}
