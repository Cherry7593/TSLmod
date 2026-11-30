package cn.zenoxs.tslmod.chat

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SendBudgetTest {
    @Test fun `rolling limit includes hello and muted or switch actions without retrying`() {
        val b = SendBudget()
        repeat(8) { assertTrue(b.admit(it.toLong())) }
        assertFalse(b.admit(999_999_999)); assertTrue(b.admit(1_000_000_000))
        assertFalse(b.admit(1_000_000_000)); assertTrue(b.admit(1_000_000_001))
    }

    @Test fun `history shares one separate allowance across every channel`() {
        val b = SendBudget()
        assertTrue(b.admit(0, history = true)); assertTrue(b.admit(1))
        assertFalse(b.admit(999_999_999, history = true)); assertTrue(b.admit(1_000_000_000, history = true))
    }
}
