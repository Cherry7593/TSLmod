package cn.zenoxs.tslmod.chat

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ChatSessionTest {
    private var hellos = 0
    private var viewResets = 0
    private val session = ChatSession<Any> { viewResets++ }
    private val state = session.state
    private fun hello(): Boolean { hellos++; return true }
    private val snapshot = Packet.State("pm", "Alex", listOf("pm", "local").map {
        Channel(it, it, "#FFFFFF", muted = false, canSpeak = true)
    }, first = true, last = true)
    private fun line(n: Long, peer: String? = null) = ChatLine("m$n", n, "Alex", "{}", peer)

    private var onlineRequests = 0
    private fun receive(connection: Any, packet: Packet) {
        if (session.receivingFrom(connection)) session.accept(packet, browsing = true) { onlineRequests++ }
    }

    @Test fun `only the first complete snapshot per connection requests online even without reply`() {
        val c = Any(); session.join(c, ::hello)
        receive(c, snapshot.copy(last = false)); assertEquals(0, onlineRequests)
        receive(c, snapshot.copy(first = false, channels = emptyList())); assertEquals(1, onlineRequests)
        receive(c, snapshot); session.unregister(c); session.register(c, ::hello); receive(c, snapshot)
        assertEquals(1, onlineRequests)
        assertTrue(session.budget.admit(0, online = true))
        val next = Any(); session.join(next, ::hello); receive(next, snapshot)
        assertEquals(2, onlineRequests); assertTrue(session.budget.admit(0, online = true))
    }

    @Test fun `a new level on the same play connection continues history and live chat without a snapshot`() {
        // Respawn replaces the level object, not the play handler used for incoming payloads.
        data class Level(val dimension: String, val connection: Any)
        val overworld = Level("overworld", Any())
        session.join(overworld.connection, ::hello)
        receive(overworld.connection, snapshot)
        receive(overworld.connection, Packet.OnlinePlayers(listOf("Alex"), true, true))
        state.select("pm:Alex"); state.select("local")
        receive(overworld.connection, Packet.Message("pm", line(1, "Alex")))
        receive(overworld.connection, Packet.History("local", listOf(line(2)), first = true, last = false))

        val nether = overworld.copy(dimension = "the_nether")
        receive(nether.connection, Packet.History("local", listOf(line(3)), first = false, last = true))
        receive(nether.connection, Packet.Message("local", line(4)))
        assertTrue(state.ready); assertEquals("pm", state.activeChannel); assertEquals("Alex", state.pmTarget)
        assertEquals("local", state.selected); assertEquals(snapshot.channels, state.channels)
        assertEquals(listOf(line(1, "Alex")), state.lines("pm")); assertEquals(1, state.unread("pm"))
        assertEquals(listOf(line(2), line(3), line(4)), state.lines("local"))
        assertEquals(listOf("Alex"), state.contacts); assertEquals(listOf("Alex"), state.onlinePlayers)
        assertEquals(1, hellos); assertEquals(1, viewResets)
    }

    @Test fun `JOIN replaces the old session even without DISCONNECT and stale callbacks do nothing`() {
        val a = Any(); val b = Any()
        session.join(a, ::hello); receive(a, snapshot); state.select("local")
        receive(a, Packet.Message("pm", line(1, "Alex")))
        receive(a, Packet.History("local", listOf(line(2)), first = true, last = false))
        receive(a, Packet.OnlinePlayers(listOf("Alex"), true, true)); state.select("pm:Alex")
        assertTrue(state.contacts.isNotEmpty()); assertNotNull(state.onlinePlayers)
        session.join(b, ::hello)
        assertTrue(state.contacts.isEmpty()); assertNull(state.onlinePlayers)
        assertFalse(state.ready); assertEquals("", state.selected); assertNull(state.pmTarget)
        assertNull(state.recentPeer); assertTrue(state.channels.isEmpty()); assertTrue(state.lines("pm").isEmpty())
        assertEquals(0, state.unread("pm")); assertEquals(2, hellos)
        session.register(a, ::hello); session.unregister(a); session.disconnect(a); receive(a, snapshot)
        assertFalse(state.ready); assertEquals(2, viewResets); assertTrue(session.receivingFrom(b))
        receive(b, snapshot); receive(b, Packet.History("local", emptyList(), first = false, last = true))
        assertTrue(state.lines("local").isEmpty()); receive(b, Packet.Message("local", line(3)))
        receive(b, Packet.OnlinePlayers(listOf("Alex"), true, true)); state.select("pm:Alex")
        assertTrue(state.contacts.isNotEmpty()); assertNotNull(state.onlinePlayers)
        session.disconnect(b)
        assertTrue(state.contacts.isEmpty()); assertNull(state.onlinePlayers)
        assertFalse(state.ready); assertTrue(state.lines("local").isEmpty()); assertFalse(session.receivingFrom(b))
        session.register(b, ::hello); assertEquals(2, hellos); assertEquals(3, viewResets)
    }

    @Test fun `switching subservers forgets the previous custom catalog and its staged history`() {
        val old = Any(); val next = Any()
        fun catalog(vararg ids: String) = Packet.State(ids.first(), null, ids.map { Channel(it, it, "", false, true) }, true, true)
        session.join(old, ::hello); receive(old, catalog("trade", "party_1")); state.select("trade")
        receive(old, Packet.Message("party_1", line(1))); receive(old, Packet.History("trade", listOf(line(2)), true, false))
        session.join(next, ::hello); receive(next, catalog("mini-game", "trade"))
        receive(old, catalog("party_1")); receive(old, Packet.Message("trade", line(3)))
        receive(next, Packet.History("trade", listOf(line(4)), false, true))
        assertEquals(listOf("mini-game", "trade"), state.channels.map(Channel::id)); assertEquals("mini-game", state.activeChannel)
        assertEquals("mini-game", state.selected); assertTrue(state.lines("trade").isEmpty()); assertEquals(0, state.unread("party_1"))
        state.select("mini-game"); receive(next, Packet.Message("trade", line(5)))
        assertEquals(1, state.unread("trade")); assertEquals(listOf(line(5)), state.lines("trade"))
    }

    @Test fun `late advertisement sends one hello and revocation hides tabs without erasing history`() {
        val c = Any()
        session.join(c) { false }; assertFalse(session.receivingFrom(c))
        session.register(c, ::hello); session.register(c, ::hello); receive(c, snapshot)
        state.select("local"); receive(c, Packet.Message("pm", line(1, "Alex")))
        session.unregister(c); assertFalse(state.ready); assertFalse(session.receivingFrom(c))
        session.register(c, ::hello); assertFalse(state.ready); receive(c, snapshot)
        assertTrue(state.ready); assertEquals("local", state.selected); assertEquals(1, state.unread("pm"))
        assertEquals(1, state.lines("pm").size); assertEquals(1, hellos); assertEquals(1, viewResets)
    }
}
