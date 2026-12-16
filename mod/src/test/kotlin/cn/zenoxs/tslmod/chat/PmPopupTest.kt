package cn.zenoxs.tslmod.chat

import cn.zenoxs.tslmod.chat.Channel
import cn.zenoxs.tslmod.chat.ChatLine
import cn.zenoxs.tslmod.chat.ChatState
import cn.zenoxs.tslmod.chat.Packet
import cn.zenoxs.tslmod.chat.PmPopup.Action
import cn.zenoxs.tslmod.chat.PmPopup.Mode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PmPopupTest {
    private val p = PmPopup()
    private val names = List(30) { "Player$it" }
    private fun frame(online: List<String>? = names) = p.layout(225, 204, 94, names, online, "pLaYeR0")!!
    private fun click(f: PmPopup.Frame, y: Int, button: Int = 0, x: Int = f.x + 3) =
        p.click(f, x.toDouble(), y.toDouble(), button)

    @Test fun `main enters most recent peer without clearing aggregate and arrow only toggles`() {
        assertEquals(Action.Select("pm:Player0"), p.mainClick("global", names))
        assertEquals(Mode.CLOSED, p.mode)
        p.mainClick("pm:Player0", names)
        assertEquals(Mode.CONTACTS, p.mode)
        assertEquals(Action.None, click(frame(), frame().top))
        p.toggle()
        assertEquals(Mode.CLOSED, p.mode)
        p.toggle()
        assertEquals(Action.Select("pm"), click(frame(), frame().top + 2))
        assertEquals(Mode.CLOSED, p.mode)
    }

    @Test fun `empty first click selects summary and leaves contacts open`() {
        assertEquals(Action.Select("pm"), p.mainClick("global", emptyList()))
        assertEquals(Mode.CONTACTS, p.mode)
        assertEquals(Action.None, p.mainClick("pm", emptyList()))
        assertEquals(Mode.CLOSED, p.mode)
    }

    @Test fun `clipped contact list scrolls yet footer and summary stay fixed`() {
        p.open()
        val f = frame()
        assertTrue(f.x < 204 && f.x + f.width <= 225 && f.top >= 0 && f.bottom <= 94)
        assertTrue(f.names.size in 1 until names.size)
        assertTrue(p.scroll(f, f.x + 4.0, f.top + 3.0, -1.0))
        val next = frame()
        assertEquals(f.top, next.top)
        assertEquals(f.footerY, next.footerY)
        assertEquals("Player1", next.names.first())
        assertEquals(Action.Remove("Player1"), click(next, next.bodyY + 1, 2))
        assertEquals(Action.Remove("Player1"), click(next, next.bodyY + 1, x = next.x + next.width - 3))
        assertEquals(Action.None, click(next, next.bodyY + 1, 1))
        assertNull(click(next, next.bottom))
        assertFalse(p.scroll(next, -1.0, next.top.toDouble(), -1.0))
        assertEquals(Action.Select("pm:Player1"), click(next, next.bodyY + 1))
    }

    @Test fun `ten visible contact rows still allow reaching older unread conversations`() {
        val state = ChatState()
        val pm = Channel("pm", "私聊", "", false, true)
        state.accept(Packet.State("global", null, listOf(pm), true, true))
        repeat(11) { i ->
            val line = ChatLine("m$i", i.toLong(), "P$i", "{}", "P$i")
            state.accept(Packet.Message("pm", line), browsing = false)
        }
        p.open()
        fun contacts() = p.layout(320, 200, 200, state.contacts, null, null)!!
        val first = contacts(); assertEquals(10, first.names.size); assertFalse("P0" in first.names)
        p.scroll(first, first.x + 2.0, first.bodyY + 1.0, -1.0)
        assertEquals("P0", contacts().names.last()); assertEquals(1, state.unread("pm:P0"))
    }

    @Test fun `picker filters case insensitively excludes self and preserves contact scroll on return`() {
        p.open()
        val f = frame()
        p.scroll(f, f.x + 3.0, f.top + 3.0, -1.0)
        assertEquals(Action.Refresh, click(f, f.footerY + 2))
        assertEquals(Mode.PICKER, p.mode)
        val picker = frame()
        assertEquals("Player1", picker.names.first())
        p.scroll(picker, picker.x + 3.0, picker.bodyY + 2.0, -1.0)
        assertEquals("Player2", frame().names.first())
        assertNotNull(frame(null).emptyText)
        p.query = "absent"
        assertNotEquals(frame(null).emptyText, frame().emptyText)
        p.query = "YER2"
        assertEquals("Player2", frame().names.first())
        val filtered = frame()
        click(filtered, filtered.footerY + 1)
        assertEquals("Player1", frame().names.first())
        click(frame(), frame().footerY + 1)
        assertEquals("", p.query)
        assertEquals(Action.Select("pm:Player1"), click(frame(), frame().bodyY + 1))
    }
}
