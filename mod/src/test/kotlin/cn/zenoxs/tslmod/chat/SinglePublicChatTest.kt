package cn.zenoxs.tslmod.chat

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SinglePublicChatTest {
    private var drafting = false
    private val s = ChatState { drafting }
    private val global = Channel("global", "综合", "", false, true)
    private val town = Channel("town", "小镇", "", false, true)
    private val pm = Channel("pm", "私聊", "", false, true)
    private val catalog = listOf(global, town, pm)
    private val switches = mutableListOf<Pair<String, String?>>()
    private val history = mutableListOf<String>()

    private fun state(active: String, rows: List<Channel> = catalog) = Packet.State(
        active.substringBefore(':'), active.substringAfter(':', "").ifEmpty { null }, rows, true, true,
    )
    private fun ack(active: String) = s.accept(state(active))
    private fun click(view: String, sent: Boolean = true) = s.click(view, { channel, peer, _ ->
        switches.add(channel to peer)
        sent
    }, { history.add(it) })

    private fun assertBlocked(view: String) {
        assertEquals(view, s.selected)
        assertTrue(s.blockSubmit("draft", tabsEnabled = true))
        assertFalse(s.blockSubmit("  /help", tabsEnabled = true))
    }

    @Test fun `no protocol stays vanilla and both old and new global switches leave private chat`() {
        assertFalse(s.blockSubmit("draft", tabsEnabled = true))
        click("global"); assertTrue(switches.isEmpty())
        val legacy = listOf(global.copy(label = "全服"), Channel("local", "本服", "", false, true), town, pm)
        for (rows in listOf(legacy, catalog)) {
            s.reset(); switches.clear()
            s.accept(state("pm:Alex", rows))
            assertEquals("pm:Alex", s.selected)
            assertEquals(1, s.channels.count { ChatHudPolicy.tabLabel(it) == "综合" })
            click("all"); assertEquals("pm:Alex", s.selected)
            click("global"); assertBlocked("global")
            assertEquals(listOf("global" to null), switches); assertTrue(history.isEmpty())
            assertEquals("Alex", s.pmTarget)
            s.accept(state("pm:Alex", rows)); assertBlocked("global")
            s.accept(state("global", rows)); assertNull(s.sendBlock()); assertNull(s.pmTarget)
        }
        assertEquals(listOf("综合", "小镇", "私聊"), s.channels.map(ChatHudPolicy::tabLabel))
        ack("town"); click("global"); assertBlocked("global")
        ack("global"); assertNull(s.sendBlock())
        click("global"); assertEquals(listOf("global"), history); assertBlocked("global")
        ack("global"); assertNull(s.sendBlock())
    }

    @Test fun `numbered switches recover after loss and reject stale matching acknowledgements`() {
        fun reply(channel: String, number: Long) = s.accept(state(channel).copy(switchId = number))
        val sent = mutableListOf<Long?>()
        fun switch(channel: String) = s.click(channel, { _, _, number -> sent.add(number) })
        reply("pm:Bob", 0)
        switch("global"); switch("town"); switch("global")
        assertEquals(listOf(1L, 2L, 3L), sent)
        reply("global", 1); assertBlocked("global")
        // The middle request was throttled. Only the most recent intent matters.
        reply("global", 3); assertNull(s.sendBlock())
        switch("pm:Alice"); switch("global")
        reply("global", 3); assertBlocked("global")
        reply("pm:Alice", 4); assertBlocked("global")
        reply("global", 5); assertNull(s.sendBlock())
    }

    @Test fun `old ACK of the same target does not release a later draft`() {
        ack("town")
        click("global"); click("pm:Alex"); click("global")
        assertEquals(listOf("global" to null, "pm" to "Alex", "global" to null), switches)
        ack("global"); assertBlocked("global")
        ack("global"); assertBlocked("global")
        ack("pm:alex"); assertBlocked("global")
        ack("global"); assertNull(s.sendBlock()); assertEquals("global", s.selected)
        click("pm:Bo"); click("town"); click("pm:Bo")
        ack("pm:BO"); assertBlocked("pm:Bo")
        ack("town"); assertBlocked("pm:Bo")
        ack("pm:bo"); assertNull(s.sendBlock())
    }

    @Test fun `only a matching complete snapshot begun after the click can confirm it`() {
        ack("town")
        val first = state("global").copy(last = false, channels = listOf(global))
        val last = state("global").copy(first = false, channels = listOf(town, pm))
        s.accept(first); assertBlocked("town")
        click("global"); s.accept(last); assertBlocked("global")
        s.accept(first); assertBlocked("global")
        s.discardPartial(); s.accept(last); assertBlocked("global")
        s.accept(first); s.accept(last); assertNull(s.sendBlock())
    }

    @Test fun `budget refusal pins the new intent even when old state already said global`() {
        ack("global"); click("town")
        val budget = SendBudget()
        repeat(8) { assertTrue(budget.admit(0)) }
        s.click("global", { _, _, _ -> budget.admit(0) })
        assertEquals(ChatState.SendBlock.RETRY, s.sendBlock())
        ack("town"); assertBlocked("global")
        ack("global"); assertBlocked("global")
        assertTrue(s.blockSubmit("draft", tabsEnabled = false))
        s.click("global", { _, _, _ -> budget.admit(1_000_000_000L) }); assertBlocked("global")
        ack("global"); assertNull(s.sendBlock())
        ack("pm:Alex"); click("global", sent = false); assertBlocked("global")
        ack("pm:Alex"); assertBlocked("global")
    }

    @Test fun `active outside catalog and removed or read only targets never license a fallback`() {
        s.accept(state("local", listOf(town, global))); assertBlocked("global")
        assertEquals("local", s.activeChannel)
        s.accept(state("pm:Alex", listOf(global, town))); assertBlocked("global")
        assertTrue(s.contacts.isEmpty())
        s.accept(state("town", listOf(global.copy(canSpeak = false), town)))
        click("global"); assertBlocked("global"); assertTrue(switches.isEmpty())
        assertEquals(ChatState.SendBlock.UNAVAILABLE, s.sendBlock())
        ack("town"); assertBlocked("global")
        click("global"); s.accept(state("town", listOf(town)))
        assertBlocked("town")
        ack("town"); click("global"); ack("global"); assertNull(s.sendBlock())
        s.accept(state("global", emptyList())); assertBlocked("")
        s.accept(state("global", listOf(global))); assertNull(s.sendBlock())
    }

    @Test fun `commands follow the server while inbox and offline guards survive unrelated updates`() {
        ack("global"); assertEquals("global", s.selected)
        ack("town"); assertEquals("town", s.selected); assertNull(s.sendBlock())
        ack("pm:Alex"); assertEquals("pm:Alex", s.selected); assertNull(s.sendBlock())
        click("pm"); ack("pm:Alex"); assertEquals("pm", s.selected)
        s.accept(Packet.OnlinePlayers(listOf("Bob"), true, true))
        assertEquals(ChatState.SendBlock.OFFLINE, s.sendBlock())
        ack("pm:Bob"); assertEquals("pm:Bob", s.selected); assertNull(s.sendBlock())
        ack("global"); assertEquals("global", s.selected); assertNull(s.sendBlock())
        click("pm"); assertBlocked("pm")
        click("pm:Alex"); assertBlocked("pm:Alex"); assertTrue(switches.isEmpty())
        click("global"); ack("global"); assertNull(s.sendBlock())
    }

    @Test fun `unsolicited switch cannot redirect an existing private draft`() {
        ack("pm:Alex"); drafting = true
        ack("global"); assertBlocked("pm:Alex")
        click("global"); assertBlocked("global")
        ack("global"); assertNull(s.sendBlock())
        drafting = false
        s.accept(state("pm:Bob", listOf(pm)))
        click("global"); assertBlocked("pm:Bob")
    }

    @Test fun `revoking registration while switching keeps the draft safe until retry or a new session`() {
        ack("town"); click("global"); s.awaitSnapshot(); assertBlocked("global")
        ack("town"); assertBlocked("global")
        click("global"); ack("global"); assertNull(s.sendBlock())
        click("pm:Alex"); s.reset(); assertNull(s.sendBlock()); assertEquals("", s.selected)
        ack("town"); assertEquals("town", s.selected); assertNull(s.sendBlock())
    }

    @Test fun `global merges public history with PM but not town and reading it leaves town mentions intact`() {
        fun line(n: Int) = ChatLine("m$n", n.toLong(), "Bob", "{}")
        fun live(channel: String, n: Int, browsing: Boolean = true) =
            s.accept(Packet.Message(channel, line(n)), browsing, "Yui") { "@Yui" }
        ack("global")
        s.accept(Packet.History("global", listOf(line(1)), true, false))
        live("global", 2); live("global", 2); live("local", 4); live("town", 5); live("pm", 6, false)
        s.accept(Packet.History("global", listOf(line(2)), false, true))
        live("global", 1, false)
        assertEquals(listOf(line(1), line(2), line(6)), s.lines(s.selected))
        assertEquals(0, s.unread("global")); assertEquals(0, s.mentionCount("global"))
        live("global", 3, false); live("global", 3, false)
        assertEquals(1, s.unread("global")); assertEquals(1, s.mentionCount("global"))
        assertEquals(2, s.totalMentions)
        assertEquals(1, s.unread("pm"))
        click("global"); ack("global")
        assertEquals(0, s.unread("global")); assertEquals(0, s.mentionCount("global"))
        assertEquals(1, s.totalMentions); assertEquals(1, s.mentionCount("town")); assertEquals(0, s.unread("pm"))
        s.accept(state("town"), browsing = false); assertEquals(1, s.totalMentions)
        s.markSelectedRead(); assertEquals(0, s.totalMentions)
    }
}
