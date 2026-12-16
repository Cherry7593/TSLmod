package cn.zenoxs.tslmod.chat

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ChatCodecTest {
    private val row = """{"messageId":"abc","timestamp":123,"senderName":"甲","componentJson":"{\"text\":\"你好\"}"}"""
    private val line = """{"type":"message","channel":"pm","pmPeer":"Alex","v":1,${row.drop(1)}"""
    private val channel = """{"id":"local","label":"本服","color":"#FFD166","muted":false,"canSpeak":true}"""
    private val state = """{"v":1,"type":"state","activeChannel":"local","channels":[$channel],"pmTarget":null,"first":1,"last":0}"""
    private fun decode(text: String) = ChatCodec.decode(text.encodeToByteArray())

    @Test fun `server examples decode without normalizing component text`() {
        val message = decode(line) as Packet.Message
        assertEquals("Alex", message.line.pmPeer)
        assertEquals("""{"text":"你好"}""", message.line.componentJson)
        assertEquals(Packet.State("local", null, listOf(Channel("local", "本服", "#FFD166", false, true)), true, false), decode(state))
        val history = """{"v":1,"type":"history_batch","channel":"local","messages":[$row],"first":0,"last":1}"""
        assertEquals("abc", (decode(history) as Packet.History).messages.single().messageId)
        assertNull(decode(history.replace("\"last\":1", "\"last\":true")))
    }

    @Test fun `reject bad envelope schema and nested rows`() {
        for (bad in listOf("\uFEFF$line", "$line {}", line.dropLast(1), line.replace("\"v\":1", "\"v\":1.0"),
            line.replace("\"v\":1", "\"v\":2"), line.replace("123", "\"123\""), line.replace("123", "9223372036854775808"),
            line.replace("\"pm\"", "\"pm:Alex\""), line.replace("Alex", "@"), line.replace("\"pm\"", "\"global\""),
            line.replace("\"v\":1", "\"v\":1,\"v\":1"), line.replace("\"v\":1", "\"extra\":0,\"v\":1"),
            state.replace("null", "\"Alex\""), state.replace("\"pmTarget\":null,", ""), state.replace("false", "0"),
            state.replace("\"first\":1", "\"first\":true"), state.replace("\"id\":", "\"id\":\"local\",\"id\":"),
            state.replace("\"id\":", "\"serverId\":0,\"id\":"), state.replace("[$channel]", "[$channel,$channel]"),
            state.replace("[$channel]", "[".repeat(3000) + "]".repeat(3000)), line.replace("\"type\"", "'type'"))) {
            assertNull(decode(bad), bad.take(120))
        }
        assertNull(ChatCodec.decode(line.encodeToByteArray() + 0xc0.toByte()))
        val padded = line.encodeToByteArray() + ByteArray(24576 - line.encodeToByteArray().size) { 32 }
        assertNotNull(ChatCodec.decode(padded)); assertNull(ChatCodec.decode(padded + 32.toByte()))
    }

    private fun message(id: String) = """{"v":1,"type":"message","channel":"$id",${row.drop(1)}"""
    private fun history(id: String) = """{"v":1,"type":"history_batch","channel":"$id","messages":[$row],"first":1,"last":1}"""

    @Test fun `custom channel IDs use the same wire format on every path`() {
        for (id in listOf("trade", "party_1", "mini-game", "0", "9" + "a".repeat(23))) {
            val snapshot = decode(state.replace("\"local\"", "\"$id\"")) as Packet.State
            assertEquals(id, snapshot.activeChannel); assertEquals(id, snapshot.channels.single().id)
            assertEquals(id, (decode(message(id)) as Packet.Message).channel)
            assertEquals(id, (decode(history(id)) as Packet.History).channel)
            assertEquals("""{"v":1,"type":"switch_channel","channel":"$id"}""", ChatCodec.switchChannel(id)!!.decodeToString())
            assertEquals("""{"v":1,"type":"toggle_mute","channel":"$id","muted":true}""", ChatCodec.toggleMute(id, true)!!.decodeToString())
            assertEquals("""{"v":1,"type":"request_history","channel":"$id","limit":30}""", ChatCodec.requestHistory(id)!!.decodeToString())
            assertNull(ChatCodec.switchChannel(id, "Alex")); assertNull(decode(line.replace("\"pm\"", "\"$id\"")))
        }
        assertNull(decode(history("pm")))
    }

    @Test fun `invalid or virtual IDs are not wire channels in any field`() {
        for (id in listOf("all", "pm:Alex", "GLOBAL", "", "a".repeat(25), " party", "a b", "a.b", "a/b", "_a", "-a", "聊天")) {
            assertNull(decode(state.replace("\"activeChannel\":\"local\"", "\"activeChannel\":\"$id\"")), id)
            assertNull(decode(state.replace("\"id\":\"local\"", "\"id\":\"$id\"")), id)
            assertNull(decode(message(id)), id); assertNull(decode(history(id)), id)
            assertNull(ChatCodec.switchChannel(id), id); assertNull(ChatCodec.toggleMute(id, false), id)
            assertNull(ChatCodec.requestHistory(id), id)
        }
    }

    @Test fun `online packet uses actual booleans and an array of valid player names`() {
        val wire = """{"v":1,"type":"online_players","players":["Alex_1","0"],"first":true,"last":false}"""
        assertEquals(Packet.OnlinePlayers(listOf("Alex_1", "0"), true, false), decode(wire))
        assertEquals(Packet.OnlinePlayers(emptyList(), true, true), decode(wire.replace("\"Alex_1\",\"0\"", "").replace("false", "true")))
        for (bad in listOf(wire.replace("true", "1"), wire.replace("false", "\"false\""),
            wire.replace("Alex_1", ""), wire.replace("Alex_1", "甲"), wire.replace("Alex_1", "a".repeat(17)),
            wire.replace("\"0\"", "0"), wire.replace("[\"Alex_1\",\"0\"]", "null"),
            wire.replace("\"v\":1", "\"v\":2"), wire.replace("\"v\":1", "\"v\":\"1\""),
            wire.replace("\"last\":false", "\"other\":false"), wire.replace("\"last\":false", "\"last\":false,\"extra\":0"))) {
            assertNull(decode(bad), bad)
        }
    }

    @Test fun `only numbered servers receive switch ids`() {
        fun numbered(n: String) = decode(state.replace("\"v\":1", "\"v\":1,\"switchId\":$n"))
        assertEquals(0L, (numbered("0") as Packet.State).switchId)
        assertEquals(81L, (numbered("81") as Packet.State).switchId)
        assertNull(numbered("-1"))
        assertNull(numbered("\"81\""))
        assertEquals("""{"v":1,"type":"switch_channel","channel":"global","switchId":7}""",
            ChatCodec.switchChannel("global", switchId = 7)!!.decodeToString())
        assertNull(ChatCodec.switchChannel("global", switchId = 0))
    }

    @Test fun `single public capability fits the existing v1 hello even on long builds`() {
        fun hello(version: String) = ChatCodec.hello(version)!!.decodeToString()
        val current = """{"v":1,"type":"hello","modVersion":"0.2.7+single-public"}"""
        assertEquals(current, hello("0.2.7"))
        assertEquals(current, hello("0.2.7+single-public"))
        assertNotEquals("""{"v":1,"type":"hello","modVersion":"0.2.7"}""", hello("0.2.7"))
        val prefix = "中".repeat(64 - "+single-public".length)
        assertEquals("""{"v":1,"type":"hello","modVersion":"$prefix+single-public"}""", hello("中".repeat(64)))
        val shorter = prefix.dropLast(1)
        assertEquals(hello(shorter), hello(shorter + "\uD83D\uDE00"))
        assertNull(ChatCodec.hello("+single-public"))
    }

    @Test fun `requests contain only the operation fields`() {
        assertEquals("""{"v":1,"type":"request_online"}""", ChatCodec.requestOnline()!!.decodeToString())
        assertEquals("""{"v":1,"type":"switch_channel","channel":"global"}""", ChatCodec.switchChannel("global")!!.decodeToString())
        assertEquals("""{"v":1,"type":"switch_channel","channel":"pm","pmTarget":"Alex_1"}""", ChatCodec.switchChannel("pm", "Alex_1")!!.decodeToString())
        assertEquals("""{"v":1,"type":"switch_channel","channel":"local"}""", ChatCodec.switchChannel("local", null)!!.decodeToString())
        assertEquals("""{"v":1,"type":"toggle_mute","channel":"town","muted":false}""", ChatCodec.toggleMute("town", false)!!.decodeToString())
        assertEquals("""{"v":1,"type":"request_history","channel":"global","limit":30}""", ChatCodec.requestHistory("global")!!.decodeToString()); assertNull(ChatCodec.requestHistory("pm")); assertNull(ChatCodec.toggleMute("pm", true))
        listOf("", "  ", "a\n", "v".repeat(65), "\uD800").forEach { assertNull(ChatCodec.hello(it)) }
        assertNotNull(ChatCodec.hello("中".repeat(64)))
        listOf("all", "town:1", "GLOBAL", "pm:Alex").forEach { assertNull(ChatCodec.switchChannel(it, null)); assertNull(ChatCodec.requestHistory(it)) }
        assertNull(ChatCodec.switchChannel("global", "Alex")); assertNull(ChatCodec.switchChannel("pm", null)); assertNull(ChatCodec.switchChannel("pm", "名字"))
    }
}
