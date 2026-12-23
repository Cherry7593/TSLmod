package cn.zenoxs.tslmod.chat

import cn.zenoxs.tslmod.client.chat.ChatTabView
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.contents.objects.AtlasSprite
import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 其他 Mod 改写过的原版消息与协议消息配对、借壳显示。 */
class ChatMirrorTest {
    private class Msg(val text: String)

    private var p = ChatPassthrough<Msg>()
    private var now = 10_000L
    private val wall get() = 1_700_000_000_000L + now

    private fun vanilla(msg: Msg) = p.vanillaMessage(msg.text, msg, now, wall)
    private fun proto(id: String, text: String) = p.channelMessage(id, text, wall, now, wall)
    private fun ticks(n: Int = 2) = (1..n).flatMap { now += 50; p.tick(now).map { it.payload.text } }
    private fun shown() = p.items.map { it.payload.text }

    private val decorated = listOf(
        "[12:34] Alex: hi", "[12:34:56] Alex: hi", "<22:01:05> Alex: hi", "(9:05) Alex: hi", "【22:01】Alex: hi",
        "22:01 Alex: hi", "22:01:05 Alex: hi", "10:01 PM Alex: hi",
        "[2026-12-23 22:01:05] Alex: hi", "2026/12/23 22:01 Alex: hi", "[12-23 22:01] Alex: hi", "[12月23日 22:01] Alex: hi",
        "[12:34] [全服] Alex: hi", "<22:01:05> 【本服】Alex: hi", "22:01 「小镇」Alex: hi", "[2026-12-23 22:01:05] [全服] Alex: hi",
        "§7[12:34]§r  §a[全服]§r Alex:\u00A0hi", "\u200B[12:34]\u200B Alex: hi",
        "[12:34] [12:34:56] [全服] Alex: hi", // 两个 Mod 同时加时间戳
        "[12:34:56] [!] [全服] Alex: hi", "[!] [12:34:56] [全服] Alex: hi", // Chat Tools 默认高亮前缀
    )

    @Test fun `decorated vanilla mirrors pair in every arrival order and never show twice`() {
        for (text in decorated) {
            val msg = Msg(text)

            p = ChatPassthrough() // 原版先到，协议在待定期内到达
            assertFalse(vanilla(msg)); proto("m", "Alex: hi")
            assertSame(msg, p.mirror("m"), text); assertTrue(ticks(4).isEmpty(), text)

            p = ChatPassthrough() // 协议晚到：撤回误透传的系统行，并要求刷新
            vanilla(msg); assertEquals(listOf(text), ticks())
            assertTrue(proto("m", "Alex: hi"), text)
            assertSame(msg, p.mirror("m"), text); assertTrue(shown().isEmpty(), text)

            p = ChatPassthrough() // 协议先到：原版到达时返回 true 要求刷新
            proto("m", "Alex: hi"); assertNull(p.mirror("m"))
            assertTrue(vanilla(msg), text)
            assertSame(msg, p.mirror("m"), text); assertTrue(ticks(4).isEmpty(), text)
        }
    }

    @Test fun `a timestamp in front of a protocol text that keeps its own tag still pairs`() {
        proto("m", "[私聊] Alex -> 你: hey")
        assertTrue(vanilla(Msg("[12:34:56] [私聊] Alex -> 你: hey")))
        proto("n", "[小镇] Carl: ok")
        assertTrue(vanilla(Msg("[12:34:56] Carl: ok")))
    }

    @Test fun `chat head and timestamp together still pair`() {
        fun head() = Component.`object`(AtlasSprite(AtlasSprite.DEFAULT_ATLAS, Identifier.parse("minecraft:item/apple")))
        val time = Component.literal("[12:34:56] ").withStyle(ChatFormatting.GRAY)
        val line = Component.literal("[全服] ").append(head()).append("Alex: hi")
        val messages = listOf(
            Component.empty().append(time.copy()).append(line.copy()),                // 头像在名字前
            Component.empty().append(head()).append(time.copy()).append("Alex: hi"), // 头像在行首
        )
        for ((i, message) in messages.withIndex()) {
            val msg = Msg(ChatTabView.plainText(message)!!)
            assertTrue(ChatPassthrough.hasTimestamp(msg.text))
            vanilla(msg); proto("m$i", "Alex: hi")
            assertSame(msg, p.mirror("m$i")); assertTrue(ticks(4).isEmpty())
        }
    }

    @Test fun `each mirror binds to one message and repeats keep their own`() {
        val first = Msg("[12:34:01] Alex: 1"); val second = Msg("[12:34:02] Alex: 1"); val third = Msg("[12:34:03] Alex: 1")
        proto("a", "Alex: 1"); proto("b", "Alex: 1")
        assertTrue(vanilla(first)); assertTrue(vanilla(second)); assertFalse(vanilla(third))
        assertSame(first, p.mirror("a")); assertSame(second, p.mirror("b"))
        assertEquals(listOf(third.text), ticks())
    }

    @Test fun `the same message id sent for two channels registers only once`() {
        proto("m", "Alex: hi"); proto("m", "Alex: hi")
        val msg = Msg("[12:34] Alex: hi")
        assertTrue(vanilla(msg)); proto("m", "Alex: hi")
        assertFalse(vanilla(Msg("[12:35] Alex: hi"))) // 没有多余指纹可消费
        assertSame(msg, p.mirror("m"))
    }

    @Test fun `system lines and too short remainders are not swallowed`() {
        proto("m", "Alex: hi"); proto("short", "ok"); proto("time", "12:34")
        val lines = listOf(
            "[12:34:56] Alex 被僵尸杀死了", "[12:34] [公告] 今晚维护", "[12:34:56] 余额: 10", "[12:34:56]", "[12:34] [全服]",
            "[12:34] ok", "[公告] ok", "Alex: hi there", "[99:99] [x] Alex: hi",
        )
        lines.forEach { assertFalse(vanilla(Msg(it)), it) }
        assertEquals(lines, ticks()); assertEquals(lines, shown())
        assertTrue(vanilla(Msg("ok"))) // 完全相等不受长度限制
    }

    @Test fun `pairing still expires after the window`() {
        proto("m", "Alex: hi"); now += ChatPassthrough.WINDOW_MILLIS + 1
        assertFalse(vanilla(Msg("[12:34] Alex: hi"))); assertNull(p.mirror("m"))
    }

    @Test fun `retract unbinds a borrowed message and asks for a refresh`() {
        val msg = Msg("[12:34] Alex: hi"); val other = Msg("[12:34] Bob: yo")
        vanilla(msg); proto("a", "Alex: hi"); vanilla(other); proto("b", "Bob: yo")
        assertTrue(p.retract { it === msg })
        assertNull(p.mirror("a")); assertSame(other, p.mirror("b"))
        assertFalse(p.retract { it === msg }); assertTrue(ticks(4).isEmpty())
    }

    @Test fun `reset and capacity release borrowed messages`() {
        p = ChatPassthrough(mirrorLimit = 2)
        for (id in listOf("a", "b", "c")) { proto(id, "Alex: $id"); assertTrue(vanilla(Msg("[12:34] Alex: $id"))) }
        assertNull(p.mirror("a")); assertEquals("[12:34] Alex: b", p.mirror("b")?.text); assertEquals("[12:34] Alex: c", p.mirror("c")?.text)
        p.reset()
        assertNull(p.mirror("b")); assertNull(p.mirror("c"))
        assertFalse(p.retract { true })
    }

    @Test fun `own timestamp is skipped only when the borrowed message already has one`() {
        for (text in decorated) assertFalse(ChatCopyLayout.needsTimestamp(true, text), text)
        for (text in listOf("Alex: hi", "[全服] Alex: hi", "[!] Alex: hi", "Alex: [12:34] hi", "[全服] Alex: 12:34 见"))
            assertTrue(ChatCopyLayout.needsTimestamp(true, text), text)
        assertTrue(ChatCopyLayout.needsTimestamp(true, null)) // 历史或未配对：显示协议原文
        assertFalse(ChatCopyLayout.needsTimestamp(false, "Alex: hi")); assertFalse(ChatCopyLayout.needsTimestamp(false, null))
    }
}
