package cn.zenoxs.tslmod.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ChatAlertSummaryTest {
    @Test fun `pill follows the scaled top of the chat and stays on screen`() {
        assertEquals(184, ChatAlertSummary.top(240, 0, 9, 1.0, 13))
        assertEquals(161, ChatAlertSummary.top(240, 5, 9, .5, 13))
        assertEquals(2, ChatAlertSummary.top(240, 20, 12, 1.0, 13))
    }

    @Test fun `pill avoids only the rows the rendered chat still shows`() {
        // 分栏只有 2 行实时消息、其余是已淡出的历史：只避让 2 行，不按原版满屏 10 行悬空。
        assertEquals(2, ChatAlertSummary.visibleRows(listOf(5, 150) + List(8) { 5_000 }, 10))
        assertEquals(0, ChatAlertSummary.visibleRows(List(10) { 1_000 }, 10))
        assertEquals(0, ChatAlertSummary.visibleRows(emptyList(), 10))
        // 原版按下标固定位置画行：最上面那条可见（含淡出中）的行决定高度。
        assertEquals(4, ChatAlertSummary.visibleRows(listOf(300, 10, 400, 199, 900), 10))
        assertEquals(3, ChatAlertSummary.visibleRows(listOf(1, 2, 3, 4, 5), 3))
        assertEquals(0, ChatAlertSummary.visibleRows(listOf(1), 0))
    }

    @Test fun `no count draws nothing and positive counts remain independent`() {
        assertEquals(emptyList<String>(), ChatAlertSummary.labels(0, -1))
        assertEquals(listOf("私聊 +2"), ChatAlertSummary.labels(2, 0))
        assertEquals(listOf("@你 +3"), ChatAlertSummary.labels(0, 3))
        assertEquals(listOf("私聊 +99+", "@你 +99"), ChatAlertSummary.labels(Int.MAX_VALUE, 99))
    }
}
