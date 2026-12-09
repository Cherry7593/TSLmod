package cn.zenoxs.tslmod.chat

import cn.zenoxs.tslmod.chat.ChatTabLayout.ARROW_WIDTH
import cn.zenoxs.tslmod.chat.ChatTabLayout.GAP
import cn.zenoxs.tslmod.chat.ChatTabLayout.Hit
import cn.zenoxs.tslmod.chat.ChatTabLayout.MIN_LABEL
import cn.zenoxs.tslmod.chat.ChatTabLayout.PAD
import cn.zenoxs.tslmod.chat.ChatTabLayout.TabSize
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChatTabLayoutTest {
    private fun rightEdge(row: ChatTabLayout.Row): Int =
        maxOf(row.tabs.lastOrNull()?.let { it.x + it.width } ?: 0, row.nextArrowX?.plus(ARROW_WIDTH) ?: 0)

    @Test fun `settings panel uses the same bounds for drawing toggles and hit testing`() {
        for (w in listOf(130, 320, 1920)) {
            val p = ChatTabLayout.SettingsPanel(w, 240, 5)
            assertTrue(p.left >= ChatTabLayout.EDGE && p.right <= w)
            assertTrue(p.bottom < ChatTabLayout.rowTop(240)); assertNull(p.rowAt(p.left + 3.0, p.top + 2.0))
            for (i in 0..4) assertEquals(i, p.rowAt(p.right - 1.0, p.switchY(i).toDouble()))
            assertNull(p.rowAt(p.right.toDouble(), p.switchY(0).toDouble())); assertNull(p.rowAt(p.left.toDouble(), p.bottom - 1.0))
        }
    }

    @Test fun `seven settings rows keep a clear gap between the longest label and its status`() {
        val cjk = 9 // 原版字体中文字形宽 8 + 1 像素间距
        val label = "左下栏跟随当前频道".length * cjk
        val status = cjk
        for (w in listOf(320, 427, 1920)) {
            val p = ChatTabLayout.SettingsPanel(w, 240, 7, label, status)
            assertEquals(ChatTabLayout.SETTINGS_WIDTH, p.right - p.left) // 定稿文案放得下，宽度不变
            val gap = (p.right - ChatTabLayout.SETTINGS_INSET - status) - (p.left + ChatTabLayout.SETTINGS_INSET + label)
            assertTrue(gap >= ChatTabLayout.SETTINGS_STATUS_GAP, "gap=$gap")
            assertTrue(p.top >= 0 && p.bottom < ChatTabLayout.rowTop(240))
            for (i in 0..6) assertEquals(i, p.rowAt(p.left + 1.0, p.switchY(i) + 1.0))
            assertNull(p.rowAt(p.left + 1.0, p.bottom.toDouble()))
        }
        // 资源包放大字体时面板向左加宽，仍保证间距，但不超出屏幕。
        val wide = ChatTabLayout.SettingsPanel(1920, 240, 7, 200, 20)
        assertEquals(ChatTabLayout.SETTINGS_INSET * 2 + 200 + ChatTabLayout.SETTINGS_STATUS_GAP + 20, wide.right - wide.left)
        val narrow = ChatTabLayout.SettingsPanel(150, 240, 7, 200, 20)
        assertEquals(ChatTabLayout.EDGE, narrow.left)
    }

    @Test
    fun `row sits between vanilla messages and input box`() {
        val h = 240
        val top = ChatTabLayout.rowTop(h)
        // 原版打开聊天时消息底边在 H-40，输入框底色从 H-14 开始。
        assertTrue(top >= h - 40)
        assertTrue(top + ChatTabLayout.ROW_HEIGHT <= ChatTabLayout.accentY(h))
        assertEquals(h - 14, ChatTabLayout.accentY(h) + 1)
    }

    @Test
    fun `tabs keep natural width when they fit`() {
        val tabs = listOf(TabSize(24), TabSize(36, badgeWidth = 9), TabSize(12))
        val row = ChatTabLayout.arrange(tabs, 1, 2, 400)
        assertEquals(listOf(0, 1, 2), row.tabs.map { it.index })
        assertEquals(listOf(24, 36, 12), row.tabs.map { it.labelWidth })
        assertEquals(2, row.tabs[0].x)
        assertEquals(PAD * 2 + 36 + ChatTabLayout.BADGE_GAP + 9, row.tabs[1].width)
        assertEquals(row.tabs[0].x + row.tabs[0].width + GAP, row.tabs[1].x)
        assertNull(row.prevArrowX)
        assertNull(row.nextArrowX)
    }

    @Test
    fun `long labels shrink evenly before anything is hidden`() {
        val tabs = List(4) { TabSize(80) }
        val row = ChatTabLayout.arrange(tabs, 0, 0, 200)
        assertEquals(4, row.tabs.size)
        assertTrue(row.tabs.all { it.labelWidth in MIN_LABEL until 80 })
        assertTrue(rightEdge(row) <= 200)
    }

    @Test
    fun `overflow keeps selected tab visible with arrows for hidden sides`() {
        val tabs = List(12) { TabSize(40) }
        val row = ChatTabLayout.arrange(tabs, 7, 2, 150)
        assertTrue(7 in row.firstShown..row.lastShown)
        assertNotNull(row.prevArrowX)
        assertNotNull(row.nextArrowX)
        assertTrue(rightEdge(row) <= 2 + 150)
        assertEquals(Hit.Prev, ChatTabLayout.hit(row, 100, row.prevArrowX!! + 1.0, 105.0))
        assertEquals(Hit.Next, ChatTabLayout.hit(row, 100, row.nextArrowX!! + 1.0, 105.0))
    }

    @Test
    fun `layout never exceeds the available width`() {
        val random = Random(7)
        repeat(500) {
            val tabs = List(random.nextInt(1, 15)) { TabSize(random.nextInt(0, 120), if (random.nextBoolean()) random.nextInt(6, 20) else 0) }
            // 原版 GUI 宽度至少 320，减去“发往”提示后页签区也远大于 80。
            val max = random.nextInt(80, 500)
            val selected = random.nextInt(-1, tabs.size)
            val row = ChatTabLayout.arrange(tabs, selected, 2, max)
            assertTrue(row.tabs.isNotEmpty())
            assertTrue(rightEdge(row) <= 2 + max) { "tabs=$tabs max=$max row=$row" }
            if (selected >= 0) assertTrue(selected in row.firstShown..row.lastShown)
            assertTrue(row.tabs.all { it.labelWidth >= 0 })
        }
    }

    @Test
    fun `mention and unread reserve separate spaces including when red badge is hidden`() {
        fun placed(red: Int) = ChatTabLayout.arrange(listOf(TabSize(20, red, mentionWidth = 15)), 0, 0, 120).tabs.single()
        assertEquals(20 + PAD * 2 + ChatTabLayout.BADGE_GAP + 15, placed(0).width)
        assertEquals(placed(0).width + ChatTabLayout.BADGE_GAP + 9, placed(9).width)
    }

    @Test
    fun `busy selected tab never collides with fixed controls on narrow pages`() {
        val tabs = List(7) { TabSize(60, 23, mentionWidth = 30) }
        for (max in 1..120) {
            val row = ChatTabLayout.arrange(tabs, 3, 0, max)
            assertTrue(rightEdge(row) <= max, "max=$max row=$row")
            if (max >= 100) assertEquals(3, row.tabs.single().index)
        }
    }

    @Test
    fun `hit test only answers inside the row`() {
        val row = ChatTabLayout.arrange(listOf(TabSize(20), TabSize(20)), 0, 2, 300)
        val second = row.tabs[1]
        assertEquals(Hit.Tab(1), ChatTabLayout.hit(row, 50, second.x + 0.5, 50.0))
        assertNull(ChatTabLayout.hit(row, 50, second.x + 0.5, 49.0))
        assertNull(ChatTabLayout.hit(row, 50, second.x + 0.5, 62.0))
        assertNull(ChatTabLayout.hit(row, 50, (second.x - 1).toDouble(), 55.0)) // 两个页签之间的空隙
        assertNull(ChatTabLayout.hit(row, 50, 299.0, 55.0))
    }

    @Test
    fun `badge text caps at 99`() {
        assertNull(ChatTabLayout.badgeText(0))
        assertNull(ChatTabLayout.badgeText(-3))
        assertEquals("7", ChatTabLayout.badgeText(7))
        assertEquals("99", ChatTabLayout.badgeText(99))
        assertEquals("99+", ChatTabLayout.badgeText(100))
    }

    @Test
    fun `cycle wraps both ways`() {
        assertEquals(1, ChatTabLayout.cycle(0, 1, 3))
        assertEquals(0, ChatTabLayout.cycle(2, 1, 3))
        assertEquals(2, ChatTabLayout.cycle(0, -1, 3))
        assertEquals(0, ChatTabLayout.cycle(-1, 1, 3))
        assertEquals(2, ChatTabLayout.cycle(-1, -1, 3))
        assertEquals(-1, ChatTabLayout.cycle(0, 1, 0))
    }

    @Test
    fun `channel colors accept hex, legacy codes and names`() {
        val opaque = ChatTabLayout.OPAQUE
        assertEquals(opaque or 0x55FF55, ChatTabLayout.parseColor("#55FF55"))
        assertEquals(opaque or 0x55FF55, ChatTabLayout.parseColor("55ff55"))
        assertEquals(opaque or 0x55FF55, ChatTabLayout.parseColor("0x55FF55"))
        assertEquals(opaque or 0xFFAA00, ChatTabLayout.parseColor("#fa0"))
        assertEquals(opaque or 0x55FF55, ChatTabLayout.parseColor("&a"))
        assertEquals(opaque or 0xFFAA00, ChatTabLayout.parseColor("§6"))
        assertEquals(opaque or 0x55FFFF, ChatTabLayout.parseColor("b"))
        assertEquals(opaque or 0xFFAA00, ChatTabLayout.parseColor(" GOLD "))
        assertEquals(opaque or 0x555555, ChatTabLayout.parseColor("dark_grey"))
        assertEquals(opaque or 0xFF55FF, ChatTabLayout.parseColor("light purple"))
        assertNull(ChatTabLayout.parseColor(null))
        assertNull(ChatTabLayout.parseColor(""))
        assertNull(ChatTabLayout.parseColor("&"))
        assertNull(ChatTabLayout.parseColor("rainbow"))
        assertNull(ChatTabLayout.parseColor("#12345"))
    }

    @Test
    fun `dark colors are lifted for readability`() {
        val lifted = ChatTabLayout.readable(ChatTabLayout.OPAQUE)
        assertTrue((lifted and 0xFF) >= 60)
        assertEquals(ChatTabLayout.OPAQUE or 0x55FF55, ChatTabLayout.readable(ChatTabLayout.OPAQUE or 0x55FF55))
        assertEquals(0x80123456.toInt(), ChatTabLayout.withAlpha(0xFF123456.toInt(), 0x80))
    }
}
