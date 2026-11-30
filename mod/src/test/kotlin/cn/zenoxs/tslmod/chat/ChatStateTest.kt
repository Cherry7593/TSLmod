package cn.zenoxs.tslmod.chat

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ChatStateTest {
    private val s = ChatState()
    private fun ch(id: String, muted: Boolean = false) = Channel(id, id, "#099999", muted, true)
    private fun snapshot(vararg ids: String) = s.accept(Packet.State("global", null, ids.map { ch(it) }, true, true))
    private fun row(id: Int, peer: String? = null) = ChatLine("m$id", id.toLong(), "sender", "{}", peer)
    private fun live(id: String, n: Int, peer: String? = null) = s.accept(Packet.Message(id, row(n, peer)))
    private fun history(id: String, first: Boolean, last: Boolean, vararg ns: Int) = s.accept(Packet.History(id, ns.map { row(it) }, first, last))
    private fun ids(id: String) = s.lines(id).map { it.messageId }

    @Test fun `only matching complete snapshot publishes authority`() {
        val start = Packet.State("pm", "Alex", listOf(ch("pm")), true, false)
        val end = start.copy(first = false, last = true, channels = listOf(ch("town")))
        s.accept(end); s.accept(start); live("town", 1); assertFalse(s.ready)
        s.accept(end.copy(pmTarget = "Other")); s.accept(end); assertFalse(s.ready)
        s.accept(start); s.accept(end.copy(channels = start.channels)); s.accept(end); assertFalse(s.ready)
        s.accept(start); s.accept(end)
        assertEquals(listOf("pm", "town"), s.channels.map { it.id }); assertEquals("Alex", s.pmTarget); assertTrue(s.ready)
        s.select("town"); s.select("unknown"); assertEquals("town", s.selected); assertEquals("pm", s.activeChannel)
        s.accept(start); assertEquals(2, s.channels.size)
        s.accept(Packet.State("town", null, emptyList(), true, true)); assertEquals("all", s.selected)
        assertEquals("town", s.activeChannel); assertNull(s.pmTarget); assertTrue(s.lines("town").isEmpty())
    }

    @Test fun `history is atomic per channel and merges overlapping live lines without unread replay`() {
        snapshot("local", "global", "town"); s.select("town")
        history("local", false, true, 0); history("local", true, false, 99); history("local", true, false, 1, 2)
        history("global", true, false, 5); live("local", 3); live("local", 3); live("local", 4)
        assertEquals(listOf("m3", "m4"), ids("local")); assertEquals(2, s.unread("local"))
        history("local", false, true, 2, 3); history("global", false, true, 6)
        assertEquals(listOf("m1", "m2", "m3", "m4"), ids("local")); assertEquals(listOf("m5", "m6"), ids("global"))
        live("local", 1); assertEquals(2, s.unread("local")); assertEquals(0, s.unread("global"))
        s.select("local"); assertEquals(0, s.unread("local")); live("local", 7); assertEquals(0, s.unread("local"))
    }

    @Test fun `revocation discards even staged history and forgotten PM peers`() {
        snapshot("pm", "town", "global"); s.select("global"); live("pm", 1, "Alex"); live("pm", 2, "Bob")
        assertEquals(listOf("m1"), ids("pm:alex")); assertEquals("Bob", s.recentPeer); assertEquals(2, s.unread("pm"))
        s.select("pm:Alex"); assertEquals(1, s.unread("pm")); live("town", 3); history("town", true, false, 4)
        snapshot("global"); live("town", 6); history("town", false, true, 5); snapshot("pm", "town", "global")
        assertNull(s.recentPeer); assertTrue(s.lines("pm").isEmpty()); assertEquals(0, s.unread("town")); assertEquals("all", s.selected)
        assertTrue(s.lines("town").isEmpty()); assertTrue(s.lines("all").isEmpty())
    }

    @Test fun `mute retains displayed rows but stops incoming data while read-only can still receive`() {
        snapshot("global", "local"); s.select("local"); live("global", 1)
        history("global", true, false, 2)
        s.accept(Packet.State("global", null, listOf(ch("global", muted = true), ch("local")), true, true))
        live("global", 3); history("global", true, true, 4)
        s.accept(Packet.State("global", null, listOf(ch("global").copy(canSpeak = false), ch("local")), true, true))
        history("global", false, true, 5); live("global", 6)
        assertEquals(listOf("m1", "m6"), ids("global")); assertEquals(2, s.unread("global"))
        history("global", true, true, 7); history("global", true, true)
        assertEquals(listOf("m1", "m6"), ids("global")); s.select("all"); assertEquals(2, s.unread("global"))
        s.select("global"); assertEquals(0, s.unread("global"))
    }

    @Test fun `all and closed chat preserve individual badges until that channel is viewed`() {
        snapshot("global", "local"); live("local", 1); assertEquals(1, s.unread("local"))
        s.select("local"); assertEquals(0, s.unread("local"))
        s.accept(Packet.Message("local", row(2)), browsing = false)
        assertEquals(1, s.unread("local")); s.markSelectedRead(); assertEquals(0, s.unread("local"))
    }

    @Test fun `invalid packet aborts partial snapshots without touching published state`() {
        snapshot("global"); history("global", true, false, 1)
        s.accept(Packet.State("local", null, listOf(ch("local")), true, false)); s.discardPartial()
        history("global", false, true, 2); s.accept(Packet.State("local", null, emptyList(), false, true))
        assertTrue(s.lines("global").isEmpty()); assertEquals("global", s.activeChannel)
    }

    @Test fun `bounded history batches and live cache reset together`() {
        snapshot("global", "local"); s.select("local")
        history("global", true, false, 0); repeat(3000) { history("global", false, false, it) }; history("global", false, true, 3000)
        assertTrue(s.lines("global").size in 1..200); assertEquals("m3000", ids("global").last())
        repeat(3000) { live("global", it + 3001) }; assertTrue(s.lines("global").size <= 200); assertEquals("m6000", ids("global").last())
        history("global", true, false, 7000); s.reset(); snapshot("global"); history("global", false, true, 7001)
        assertTrue(s.lines("all").isEmpty()); assertEquals(0, s.unread("global")); s.reset(); assertFalse(s.ready); assertEquals("all", s.selected)
    }
}
