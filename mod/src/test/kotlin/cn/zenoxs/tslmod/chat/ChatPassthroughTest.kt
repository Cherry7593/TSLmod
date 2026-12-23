package cn.zenoxs.tslmod.chat

import cn.zenoxs.tslmod.client.chat.ChatTabView
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.contents.objects.AtlasSprite
import net.minecraft.resources.Identifier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChatPassthroughTest {
    private val p = ChatPassthrough<String>()
    private var now = 10_000L
    private val wall get() = 1_700_000_000_000L + now

    private fun vanilla(text: String) = p.vanillaMessage(text, text, now, wall)
    private var nextId = 0
    private fun proto(text: String?, ts: Long = wall) = p.channelMessage("m${nextId++}", text, ts, now, wall)
    /** 走 [ticks] 个客户端 tick，每 tick 50ms；返回本次确认的系统行。 */
    private fun ticks(n: Int = 2): List<String> = (1..n).flatMap { now += 50; p.tick(now).map { it.payload } }
    private fun shown() = p.items.map { it.payload }

    @Test fun `normalize strips colour codes and folds whitespace including full-width spaces`() {
        assertEquals("[全服] Alex: hi there", ChatPassthrough.normalize("  §a[全服]§r  Alex:\u00A0hi\u3000 there\n"))
        assertEquals("Alex: hi", ChatPassthrough.stripTag("[全服] Alex: hi"))
        assertEquals("Alex: hi", ChatPassthrough.stripTag("「小镇」Alex: hi"))
        assertEquals("Alex: hi", ChatPassthrough.stripTag("【自定义频道】 Alex: hi"))
        assertNull(ChatPassthrough.stripTag("Alex: [hi]"))
        assertNull(ChatPassthrough.stripTag("[只有标签]"))
    }

    @Test fun `single public mirrors in either order leave only the system response`() {
        proto("Alex: hi"); assertTrue(vanilla("[综合] Alex: hi"))
        vanilla("余额: 10")
        vanilla("【综合】Bob: hey"); proto("Bob: hey")
        assertEquals(listOf("余额: 10"), ticks())
        assertEquals(listOf("余额: 10"), shown())
    }

    @Test fun `protocol first then vanilla mirror is consumed and never shown`() {
        proto("Alex: hi")
        assertTrue(vanilla("[全服] Alex: hi"))
        assertEquals(0, p.pendingCount); assertTrue(ticks(4).isEmpty()); assertTrue(shown().isEmpty())
    }

    @Test fun `vanilla first then protocol inside the hold window pairs without flicker`() {
        assertFalse(vanilla("[本服] Bob: yo"))
        now += 50; p.tick(now) // 一个 tick 后还在待定
        assertEquals(1, p.pendingCount)
        assertFalse(proto("Bob: yo"))
        assertEquals(0, p.pendingCount); assertTrue(ticks(4).isEmpty()); assertTrue(shown().isEmpty())
    }

    @Test fun `exact text and protocol carrying the tag both match`() {
        proto("[私聊] Alex -> 你: hey"); assertTrue(vanilla("[私聊] Alex -> 你: hey"))
        proto("[小镇] Carl: ok"); assertTrue(vanilla("Carl: ok"))
    }

    @Test fun `unmatched vanilla becomes a system line only after both tick and time hold`() {
        vanilla("你已传送到家")
        now += 500; assertTrue(p.tick(now).isEmpty()) // 时间够了但只过了 1 个 tick
        assertEquals(listOf("你已传送到家"), p.tick(now).map { it.payload })
        assertEquals(listOf("你已传送到家"), shown()); assertTrue(p.items.single().id.startsWith(ChatPassthrough.ID_PREFIX))

        val q = ChatPassthrough<String>()
        q.vanillaMessage("余额: 10", "余额: 10", 0, 0)
        assertTrue(q.tick(1).isEmpty()); assertTrue(q.tick(2).isEmpty()) // tick 够了但不满 100ms
        assertEquals(listOf("余额: 10"), q.tick(100).map { it.payload })
    }

    @Test fun `counts are consumed one by one so repeated identical messages are not swallowed`() {
        proto("Alex: 1"); proto("Alex: 1")
        assertTrue(vanilla("Alex: 1")); assertTrue(vanilla("Alex: 1")); assertFalse(vanilla("Alex: 1"))
        assertEquals(listOf("Alex: 1"), ticks())

        vanilla("Dup"); vanilla("Dup"); proto("Dup")
        assertEquals(listOf("Dup"), ticks())
    }

    @Test fun `late protocol retracts the leaked system copy within the window only`() {
        vanilla("Eve: late"); assertEquals(listOf("Eve: late"), ticks())
        now += 1_000
        assertTrue(proto("Eve: late")); assertTrue(shown().isEmpty())

        vanilla("Eve: later"); assertEquals(listOf("Eve: later"), ticks())
        now += ChatPassthrough.WINDOW_MILLIS + 1
        assertFalse(proto("Eve: later")); assertEquals(listOf("Eve: later"), shown())
    }

    @Test fun `protocol fingerprints expire after the window`() {
        proto("Fay: old")
        now += ChatPassthrough.WINDOW_MILLIS + 1
        assertFalse(vanilla("Fay: old")); assertEquals(listOf("Fay: old"), ticks())
    }

    @Test fun `blank and undecodable lines never pair`() {
        assertFalse(proto(null)); assertFalse(proto("   "))
        assertFalse(vanilla("")); assertFalse(vanilla("§r "))
        assertEquals(listOf("", "§r "), ticks())
    }

    @Test fun `system lines are bounded and keep arrival order`() {
        repeat(ChatPassthrough.LIMIT + 5) { vanilla("sys $it") }
        val flushed = ticks()
        assertEquals(ChatPassthrough.LIMIT, shown().size)
        assertEquals("sys 5", shown().first()); assertEquals("sys 104", shown().last())
        assertEquals(shown(), flushed)
    }

    @Test fun `timestamps follow the server clock and never go backwards`() {
        val skew = 60_000L // 服务端时钟比本地快一分钟
        proto("Gus: a", wall + skew)
        now += 300; vanilla("系统 1"); ticks()
        assertEquals(wall - 100 + skew, p.items.last().timestamp) // 到达时刻换算到服务端时间轴
        val serverB = wall + skew + 5_000
        proto("Gus: b", serverB) // 服务端时间戳跳前：之后到的系统行不得排到它前面
        vanilla("系统 2"); ticks()
        assertTrue(p.items.last().timestamp >= serverB)
        proto("Gus: c", wall + skew - 30_000) // 服务端时间倒退：系统行仍不倒序
        vanilla("系统 3"); ticks()
        assertTrue(p.items.zipWithNext().all { (a, b) -> a.timestamp <= b.timestamp })
        assertEquals(listOf("系统 1", "系统 2", "系统 3"), shown())
    }

    @Test fun `first calibration rebases lines estimated with a fast local clock`() {
        val fast = 60_000L // 本地时钟比服务端快一分钟
        fun localWall() = wall + fast
        p.vanillaMessage("登录公告", "登录公告", now, localWall()); ticks()
        p.vanillaMessage("待定中", "待定中", now, localWall())
        assertEquals(wall - 100 + fast, p.items.single().timestamp) // 未校时：只能用本地墙钟
        val server = wall
        assertTrue(p.channelMessage("ivy1", "Ivy: hi", server, now, localWall())) // 首次校时：已显示行需要重排
        assertTrue(p.items.single().timestamp < server, "公告必须排在之后的频道行前面")
        assertEquals(listOf("登录公告", "待定中"), ticks().let { shown() })
        assertTrue(p.items.last().timestamp >= p.items.first().timestamp)
        assertTrue(p.items.last().timestamp <= server)
        assertFalse(p.channelMessage("ivy2", "Ivy: again", server + 10, now, localWall())) // 只校一次
    }

    @Test fun `retract removes deleted copies from pending and shown lines`() {
        vanilla("signed 1"); ticks(); vanilla("signed 2"); vanilla("keep")
        assertTrue(p.retract { it == "signed 1" }); assertTrue(shown().isEmpty())
        assertFalse(p.retract { it == "signed 2" }) // 还在待定：不影响已显示行，但不会再透传
        assertFalse(p.retract { it == "absent" })
        assertEquals(listOf("keep"), ticks())
    }

    @Test fun `reset clears pending, system lines and dedupe windows`() {
        proto("Hal: x"); vanilla("pending"); vanilla("sys"); ticks()
        vanilla("pending 2")
        p.reset()
        assertTrue(shown().isEmpty()); assertEquals(0, p.pendingCount)
        assertFalse(vanilla("Hal: x")) // 旧连接的协议指纹不再生效
        assertEquals(ChatPassthrough.ID_PREFIX + "0", ticks().let { p.items.single().id })
    }

    @Test fun `inline object components such as chat heads do not break mirror deduplication`() {
        val head = Component.`object`(AtlasSprite(AtlasSprite.DEFAULT_ATLAS, Identifier.parse("minecraft:item/apple")))
        val beforeName = Component.literal("[生存] 『清凝序』 ")
            .append(head.copy())
            .append(Component.literal("ArtlessLove > 你好"))
        val wrappedHead = head.copy().append(Component.literal("[生存] ArtlessLove > 你好"))
        val translatable = Component.translatableWithFallback(
            "chat.type.text",
            "<%s> %s",
            Component.empty().append(head.copy()).append(Component.literal(" \u200BArtlessLove")),
            Component.literal("你好"),
        )

        assertEquals("[生存] 『清凝序』 ArtlessLove > 你好", ChatTabView.plainText(beforeName))
        assertEquals("[生存] ArtlessLove > 你好", ChatTabView.plainText(wrappedHead))
        assertEquals("< ArtlessLove> 你好", ChatTabView.plainText(translatable))

        proto("『清凝序』 ArtlessLove > 你好")
        assertTrue(vanilla(ChatTabView.plainText(beforeName)!!))
        assertTrue(ticks(4).isEmpty()); assertTrue(shown().isEmpty())

        proto("ArtlessLove > 你好")
        assertTrue(vanilla(ChatTabView.plainText(wrappedHead)!!))
        assertTrue(ticks(4).isEmpty()); assertTrue(shown().isEmpty())
    }
}
