package cn.zenoxs.tslmod.chat

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ChatMentionsTest {
    @Test fun `matches a full player token in decoded chat including unspaced Chinese`() {
        for (text in listOf("@yUi", "问问@Yui吧", "（@Yui），你好", "@Yui!")) assertTrue(ChatMentions.contains(text, "Yui"), text)
        for (text in listOf("hi@Yui.net", "bob+@Yui.net", "name@Yui", "@Yui_", "@Yuina", "Yui")) assertFalse(ChatMentions.contains(text, "Yui"), text)
    }

    @Test fun `fallback replaces only the at segment without accepting a command or email`() {
        val names = listOf("Yui", "yuki", "Bob")
        val match = ChatMentions.completion("你好，@yU 后文", 6, names)!!
        assertEquals(3, match.start); assertEquals(listOf("@Yui", "@yuki"), match.names)
        for (text in listOf("/msg @y", "abc@y", "plain", "@xxx")) assertNull(ChatMentions.completion(text, text.length, names))
        assertNull(ChatMentions.completion("@yuix", 3, names)); assertEquals(3, ChatMentions.completion("@", 1, names)!!.names.size)
    }

    @Test fun `a public only server can supply mention completions without advertising PM`() {
        val s = ChatState()
        val catalog = Packet.State("lobby", null, listOf(Channel("lobby", "大厅", "", false, true)), true, true)
        s.accept(catalog); s.accept(Packet.OnlinePlayers(listOf("Alex"), true, true)); s.accept(catalog)
        assertEquals(listOf("@Alex"), ChatMentions.completion("@al", 3, s.onlinePlayers)?.names)
        s.reset(); assertNull(s.onlinePlayers)
    }

    @Test fun `only fresh unseen authorized public messages count once and views revoke or clear them`() {
        val s = ChatState(); val line = ChatLine("a", 1, "Bob", "opaque")
        fun snapshot(vararg ids: String) = s.accept(Packet.State("one", null, ids.map { Channel(it, it, "", it == "muted", true) }, true, true))
        fun send(ch: String, id: String, browsing: Boolean = false, sender: String = "Bob") =
            s.accept(Packet.Message(ch, line.copy(messageId = id, senderName = sender)), browsing, "Yui") { "@yUi，@Yui" }
        send("one", "a"); snapshot("one", "two", "pm", "muted")
        send("one", "seen", true); send("one", "a"); send("one", "a"); send("two", "b"); send("one", "self", sender = "yUI")
        send("muted", "a"); send("absent", "a"); send("pm", "a")
        s.accept(Packet.History("one", listOf(line.copy(messageId = "history")), true, true)); send("one", "history")
        assertEquals(2, s.totalMentions); assertEquals(1, s.mentionCount("one")); s.select("one"); assertEquals(1, s.totalMentions)
        send("one", "seen2", true); send("one", "closed"); assertEquals(2, s.totalMentions)
        snapshot("two"); assertEquals("two", s.selected); assertEquals(1, s.totalMentions)
        assertFalse(s.select("all")); assertEquals(1, s.totalMentions)
        s.select("two"); assertEquals(0, s.totalMentions)
        send("two", "new"); s.awaitSnapshot(); assertEquals(0, s.totalMentions)
        snapshot("one"); send("one", "after-register"); s.reset(); assertEquals(0, s.totalMentions)
    }
}
