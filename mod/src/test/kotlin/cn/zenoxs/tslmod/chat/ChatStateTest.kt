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
        s.accept(Packet.State("town", null, emptyList(), true, true)); assertEquals("", s.selected)
        assertEquals(ChatState.SendBlock.UNAVAILABLE, s.sendBlock())
        assertEquals("town", s.activeChannel); assertNull(s.pmTarget); assertTrue(s.lines("town").isEmpty())
    }

    @Test fun `custom channels retain server order and independent state across hot reloads`() {
        val rows = listOf("trade", "party_1", "mini-game", "help", "pm", "lobby").map { ch(it) }
        val start = Packet.State("lobby", null, rows.take(3), true, false)
        s.accept(start); live("trade", 1); assertFalse(s.ready)
        s.accept(start.copy(channels = rows.drop(3), first = false, last = true))
        assertEquals(rows, s.channels); assertEquals("lobby", s.activeChannel)
        live("trade", 2); live("party_1", 3); history("trade", true, true, 1, 2)
        assertEquals(listOf("m1", "m2"), ids("trade")); assertEquals(1, s.unread("trade"))
        s.select("trade"); assertEquals(0, s.unread("trade")); assertEquals(1, s.unread("party_1"))

        history("trade", true, false, 4); history("party_1", true, false, 5)
        val changed = listOf(ch("party_1", muted = true).copy(label = "队伍", color = "#123456", canSpeak = false), ch("help"))
        val reload = Packet.State("help", null, changed, true, true)
        s.accept(reload); assertEquals(changed, s.channels); assertEquals("help", s.selected)
        live("trade", 6); live("party_1", 7); s.select("trade"); assertEquals("help", s.selected)
        s.accept(start.copy(channels = rows, last = true))
        history("trade", false, true, 8); history("party_1", false, true, 9)
        assertTrue(ids("trade").isEmpty()); assertEquals(listOf("m3"), ids("party_1"))
        assertEquals(1, s.unread("party_1")); assertEquals(0, s.unread("trade"))
    }

    @Test fun `incomplete oversized metadata does not replace the current catalog`() {
        snapshot("trade")
        val label = "x".repeat(16_384) // Each fragment fits the wire limit; the entire sequence need not.
        repeat(100) { i ->
            s.accept(Packet.State("lobby", null, listOf(ch("ch$i").copy(label = label)), i == 0, i == 99))
        }
        assertEquals(listOf("trade"), s.channels.map(Channel::id))
        snapshot("lobby"); assertEquals(listOf("lobby"), s.channels.map(Channel::id))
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

    @Test fun `global view shows private lines by time and reading it clears private badges`() {
        snapshot("global", "town", "pm"); s.select("town")
        live("global", 1); live("pm", 2, "Alex"); live("town", 3); live("pm", 4, "Bob"); live("global", 5)
        assertEquals(listOf("m1", "m2", "m4", "m5"), ids("global")); assertEquals(2, s.unread("pm"))
        s.select("global"); assertEquals(0, s.unread("pm")); assertEquals(0, s.unread("global"))
        live("pm", 6, "Alex"); assertEquals(0, s.unread("pm"))
        assertEquals(listOf("m2", "m4", "m6"), ids("pm")); assertEquals(listOf("m3"), ids("town"))
        s.accept(Packet.Message("pm", row(7, "Bob")), browsing = false); assertEquals(1, s.unread("pm"))
        assertEquals("m7", ids("global").last())
    }

    @Test fun `revocation discards even staged history and forgotten PM peers`() {
        snapshot("pm", "town", "global"); s.select("town"); live("pm", 1, "Alex"); live("pm", 2, "Bob")
        assertEquals(listOf("m1"), ids("pm:alex")); assertEquals("Bob", s.recentPeer); assertEquals(2, s.unread("pm"))
        s.select("pm:Alex"); assertEquals(1, s.unread("pm")); live("town", 3); history("town", true, false, 4)
        snapshot("global"); live("town", 6); history("town", false, true, 5); snapshot("pm", "town", "global")
        assertNull(s.recentPeer); assertTrue(s.lines("pm").isEmpty()); assertEquals(0, s.unread("town")); assertEquals("global", s.selected)
        assertTrue(s.lines("town").isEmpty()); assertTrue(s.lines("global").isEmpty())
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

    @Test fun `legacy local and closed chat preserve badges until that channel is viewed`() {
        snapshot("global", "local"); live("local", 1); assertEquals(1, s.unread("local"))
        s.select("local"); assertEquals(0, s.unread("local"))
        s.accept(Packet.Message("local", row(2)), browsing = false)
        assertEquals(1, s.unread("local")); s.markSelectedRead(); assertEquals(0, s.unread("local"))
    }

    @Test fun `reading the followed HUD marks only the selected view read and still counts others`() {
        // ChatTabs 在合上聊天框、左下角正显示该分栏时以 browsing = true 投递实时消息。
        fun msg(id: String, n: Int, text: String = "hi", peer: String? = null) =
            s.accept(Packet.Message(id, ChatLine("m$n", n.toLong(), "Bob", "{}", peer)), browsing = true, self = "Me") { text }
        snapshot("global", "local", "pm"); s.select("local")
        msg("local", 1, "@Me 看这里"); msg("global", 2, "@Me 全服"); msg("pm", 3, peer = "Alex")
        assertEquals(0, s.unread("local")); assertEquals(0, s.mentionCount("local"))
        assertEquals(1, s.unread("global")); assertEquals(1, s.mentionCount("global")); assertEquals(1, s.unread("pm"))

        s.select("pm:Alex"); msg("pm", 4, peer = "Alex"); msg("pm", 5, peer = "Bob")
        assertEquals(0, s.unread("pm:Alex")); assertEquals(1, s.unread("pm:Bob"))
        s.select("pm"); msg("pm", 6, peer = "Carl"); assertEquals(0, s.unread("pm"))

        // 有界面盖着 / F1：browsing = false，照常累计。
        s.select("global"); s.accept(Packet.Message("global", row(7)), browsing = false); assertEquals(1, s.unread("global"))
        // 旧服独有的本服消息不属于 global。
        msg("local", 8); assertEquals(1, s.unread("local"))
    }

    private fun mention(channel: String, n: Int, browsing: Boolean = false) =
        s.accept(Packet.Message(channel, row(n)), browsing, "Yui") { "@Yui 你好" }

    private fun assertPublicAlerts(global: Int, local: Int, total: Int) {
        assertEquals(global, s.unread("global")); assertEquals(global, s.mentionCount("global"))
        assertEquals(local, s.unread("local")); assertEquals(local, s.mentionCount("local"))
        assertEquals(total, s.totalMentions)
    }

    @Test fun `reading either public view suppresses both copies in either delivery order`() {
        snapshot("global", "local")
        for (view in listOf("global", "local")) {
            val other = if (view == "local") "global" else "local"
            s.select(view)
            val first = if (view == "local") 1 else 3
            mention(view, first, browsing = true)
            mention(other, first)
            assertPublicAlerts(0, 0, 0)

            mention(other, first + 1, browsing = true)
            assertEquals(1, s.mentionCount(other))
            mention(view, first + 1, browsing = true)
            assertPublicAlerts(0, 0, 0)
        }
    }

    @Test fun `closed chat alerts once per public message and reading local preserves remote alerts`() {
        snapshot("global", "local"); s.select("local")
        mention("global", 1); mention("local", 1); mention("local", 1)
        assertPublicAlerts(1, 1, 1)
        assertEquals(listOf("@你 +1"), ChatAlertSummary.labels(s.unread("pm"), s.totalMentions))
        mention("global", 2)
        assertPublicAlerts(2, 1, 2)
        s.markSelectedRead()
        assertPublicAlerts(1, 0, 1)
        mention("local", 3); mention("global", 3)
        assertPublicAlerts(2, 1, 2)
        s.select("global")
        assertPublicAlerts(0, 0, 0)
        mention("global", 4); mention("local", 4)
        s.select("local")
        assertPublicAlerts(0, 0, 0)
    }

    @Test fun `legacy global retains its own history and adds PM but never town`() {
        snapshot("global", "local", "town", "pm")
        history("local", true, true, 1); history("global", true, true, 1, 2)
        mention("global", 3); mention("local", 3)
        live("town", 4); live("pm", 5, "Alex")
        assertFalse(s.select("all")); assertTrue(ids("all").isEmpty()); assertEquals("global", s.selected)
        assertEquals(listOf("m1", "m2", "m3", "m5"), ids("global"))
        assertEquals(listOf("m1", "m3"), ids("local"))
        assertPublicAlerts(1, 1, 1)
        s.select("global")
        assertPublicAlerts(0, 0, 0)
        assertEquals(1, s.unread("town")); assertEquals(0, s.unread("pm"))
    }

    @Test fun `history suppresses a late public echo without linking town or PM badges`() {
        snapshot("global", "local", "town", "pm")
        history("local", true, true, 1)
        mention("global", 1)
        assertPublicAlerts(0, 0, 0)
        mention("global", 2); mention("local", 2); mention("town", 2); s.accept(Packet.Message("pm", row(2, "Alex")), browsing = false)
        assertEquals(2, s.totalMentions)
        s.select("local")
        assertPublicAlerts(0, 0, 1)
        assertEquals(1, s.unread("town")); assertEquals(1, s.unread("pm"))
    }

    @Test fun `invalid packet aborts partial snapshots without touching published state`() {
        snapshot("global"); history("global", true, false, 1)
        s.accept(Packet.State("local", null, listOf(ch("local")), true, false)); s.discardPartial()
        history("global", false, true, 2); s.accept(Packet.State("local", null, emptyList(), false, true))
        assertTrue(s.lines("global").isEmpty()); assertEquals("global", s.activeChannel)
    }

    @Test fun `contact order uses message time rather than delivery or browsing order`() {
        snapshot("pm"); live("pm", 50, "Alex"); live("pm", 100, "Bo"); live("pm", 1, "ALEX")
        s.select("pm:alex"); assertEquals("pm:Alex", s.selected)
        s.select("pm:New"); s.select("pm:invalid name"); assertEquals("pm:New", s.selected)
        assertEquals(listOf("Bo", "Alex", "New"), s.contacts); assertEquals("Bo", s.recentPeer)
        repeat(10) { live("pm", 200 + it, "P$it") }
        assertEquals((9 downTo 0).map { "P$it" }, s.contacts.take(10))
        assertEquals(listOf("Bo", "Alex", "New"), s.contacts.drop(10))
        s.select("pm:Fresh"); assertTrue("Fresh" in s.contacts)
        snapshot("local"); s.select("pm:Fresh"); assertTrue(s.contacts.isEmpty()); assertEquals("local", s.selected)
    }

    @Test fun `PM unread survives cache eviction and closing one contact leaves others unread`() {
        snapshot("global", "pm", "town"); s.select("town"); repeat(120) { live("pm", it, "Alex") }; live("pm", 120, "Bob"); live("pm", 120, "BOB")
        assertEquals(100, s.lines("pm").size); assertEquals(120, s.unread("pm:ALEX")); assertEquals(121, s.unread("pm"))
        s.select("pm:bob"); s.accept(Packet.Message("pm", row(121, "BoB")), browsing = false)
        s.closeContact("BOB"); assertEquals("pm", s.selected); assertEquals(120, s.unread("pm")); assertEquals(0, s.unread("pm:bob"))
        assertEquals(listOf("Alex"), s.contacts); live("pm", 122, "Bob"); assertEquals("Bob", s.contacts.first())
        s.select("pm"); assertEquals(0, s.unread("pm:Alex")); assertEquals(0, s.unread("pm"))
    }

    @Test fun `each PM contact keeps an independent history buffer while total buckets stay bounded`() {
        snapshot("pm")
        live("pm", 1, "Bob"); live("pm", 2, "Bob")
        // Alex 刷屏超过 100 条，不得把 Bob 的私聊记录挤掉；汇总视图仍截断到最近 100 条。
        repeat(120) { live("pm", 10 + it, "Alex") }
        assertEquals(listOf("m1", "m2"), ids("pm:bob"))
        assertEquals(100, s.lines("pm:Alex").size)
        assertEquals("m129", ids("pm:Alex").last())
        assertEquals(100, s.lines("pm").size)

        // 超过桶上限时淘汰最久不活跃对象，但保留正在查看的当前私聊对象。
        s.select("pm:Bob")
        repeat(80) { live("pm", 500 + it, "Peer$it") }
        assertEquals(listOf("m1", "m2"), ids("pm:Bob"))
        assertTrue(s.lines("pm:Peer0").isEmpty())
        assertEquals(listOf("m579"), ids("pm:Peer79"))
    }

    @Test fun `stale confirmation cannot send a private draft after a throttled switch back`() {
        fun ack(name: String) = s.accept(Packet.State("pm", name, listOf(ch("pm")), true, true))
        ack("Alex"); assertEquals("pm:Alex", s.selected); assertNull(s.sendBlock())
        s.click("pm:Bob", { _, _, _ -> true })
        s.click("pm:Alex", { _, _, _ -> false })
        assertEquals(ChatState.SendBlock.RETRY, s.sendBlock())
        ack("Bob"); assertEquals("pm:Alex", s.selected); assertNotNull(s.sendBlock())
        s.click("pm:Alex", { _, _, _ -> true }); ack("Alex"); assertNull(s.sendBlock())
        s.accept(Packet.OnlinePlayers(emptyList(), true, true))
        for (view in listOf("pm:Alex", "pm")) {
            s.select(view); assertEquals(ChatState.SendBlock.OFFLINE, s.sendBlock())
        }
        s.awaitSnapshot(); assertNull(s.sendBlock())
    }

    @Test fun `online roster commits complete bounded snapshots only`() {
        fun online(first: Boolean, last: Boolean, vararg names: String) = s.accept(Packet.OnlinePlayers(names.toList(), first, last))
        snapshot("pm"); online(false, true, "Orphan"); assertNull(s.isOnline("Orphan"))
        online(true, false, "Stale"); online(true, false, "Alex"); online(false, true, "ALEX", "Bob")
        assertEquals(listOf("Alex", "Bob"), s.onlinePlayers); assertEquals(true, s.isOnline("alex")); assertEquals(false, s.isOnline("Other"))
        online(true, false, "Partial"); s.discardPartial(); online(false, true); assertEquals(true, s.isOnline("Bob"))
        s.accept(Packet.OnlinePlayers((0..65536).map { "p$it" }, true, false)); online(false, true); assertEquals(true, s.isOnline("Bob"))
        online(true, true); assertEquals(emptyList<String>(), s.onlinePlayers); assertEquals(false, s.isOnline("Bob"))
        online(true, false, "Stale"); snapshot("local"); snapshot("pm"); online(false, true); assertNull(s.onlinePlayers)
        online(true, true, "Alex"); s.reset(); assertNull(s.onlinePlayers)
    }

    @Test fun `bounded history batches and live cache reset together`() {
        snapshot("global", "local"); s.select("local")
        history("global", true, false, 0); repeat(3000) { history("global", false, false, it) }; history("global", false, true, 3000)
        assertTrue(s.lines("global").size in 1..200); assertEquals("m3000", ids("global").last())
        repeat(3000) { live("global", it + 3001) }; assertTrue(s.lines("global").size <= 200); assertEquals("m6000", ids("global").last())
        history("global", true, false, 7000); s.reset(); snapshot("global"); history("global", false, true, 7001)
        assertTrue(s.lines("global").isEmpty()); assertEquals(0, s.unread("global")); s.reset(); assertFalse(s.ready); assertEquals("", s.selected)
    }
}
