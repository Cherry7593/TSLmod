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

    @Test fun `requests contain only the operation fields`() {
        assertEquals("""{"v":1,"type":"hello","modVersion":"1.2"}""", ChatCodec.hello("1.2")!!.decodeToString())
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
