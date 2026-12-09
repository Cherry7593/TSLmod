package cn.zenoxs.tslmod.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChatFadeTicksTest {
    @Test fun `live arrivals keep their first tick across rebuilds`() {
        val f = ChatFadeTicks()
        assertTrue(f.arrived("m1", 100)); assertFalse(f.arrived("m1", 900)) // 历史回显 / 重复到达不刷新
        assertEquals(100, f.addedTime("m1", 150)); assertEquals(100, f.addedTime("m1", 5_000))
    }

    @Test fun `pure history is already faded out when shown on the closed HUD`() {
        val f = ChatFadeTicks()
        for (now in listOf(0, 7, 199, 200, 123_456)) {
            val age = now - f.addedTime("history", now)
            assertFalse(ChatFadeTicks.visible(age), "now=$now")
            assertTrue(age >= ChatFadeTicks.FADE_TICKS)
        }
    }

    @Test fun `visibility matches the vanilla 200 tick fade`() {
        assertTrue(ChatFadeTicks.visible(0)); assertTrue(ChatFadeTicks.visible(199))
        assertFalse(ChatFadeTicks.visible(200)); assertFalse(ChatFadeTicks.visible(-1))
    }

    @Test fun `capacity evicts the oldest record and clear forgets everything`() {
        val f = ChatFadeTicks(capacity = 2)
        f.arrived("a", 1); f.arrived("b", 2); f.arrived("c", 3)
        assertEquals(ChatFadeTicks.stale(10), f.addedTime("a", 10))
        assertEquals(2, f.addedTime("b", 10)); assertEquals(3, f.addedTime("c", 10))
        f.clear(); assertEquals(ChatFadeTicks.stale(10), f.addedTime("c", 10))
    }
}
