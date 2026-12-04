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

    @Test fun `online uses both a five second cooldown and the common budget`() {
        val b = SendBudget()
        repeat(8) { assertTrue(b.admit(0)) }
        assertFalse(b.admit(1, online = true))
        assertTrue(b.admit(1_000_000_000, online = true))
        assertTrue(b.admit(1_000_000_000, history = true))
        assertFalse(b.admit(1_000_000_000, online = true))
        repeat(6) { assertTrue(b.admit(1_000_000_000)) }
        assertFalse(b.admit(1_000_000_000))
        assertFalse(b.admit(5_999_999_999, online = true))
        assertTrue(b.admit(6_000_000_000, online = true))
    }

    @Test fun `history shares one separate allowance across every channel`() {
        val b = SendBudget()
        assertTrue(b.admit(0, history = true)); assertTrue(b.admit(1))
        assertFalse(b.admit(999_999_999, history = true)); assertTrue(b.admit(1_000_000_000, history = true))
    }
}
