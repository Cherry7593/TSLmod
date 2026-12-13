package cn.zenoxs.tslmod.community

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CommunityChannelsScrollTest {
    @Test
    fun `six channels map to feed kinds with their empty copy`() {
        assertEquals(
            listOf(null, "moment", "thread", "commission", "collection", "record"),
            FeedChannel.entries.map { it.kind },
        )
        assertEquals(
            listOf(CommunityText.CHANNEL_ALL, CommunityText.CHANNEL_MOMENT, CommunityText.CHANNEL_THREAD,
                CommunityText.CHANNEL_COMMISSION, CommunityText.CHANNEL_COLLECTION, CommunityText.CHANNEL_RECORD),
            FeedChannel.entries.map { it.labelKey },
        )
        assertEquals(CommunityText.EMPTY_COMMISSION, FeedChannel.COMMISSION.emptyKey)
        assertEquals(CommunityText.EMPTY_COLLECTION, FeedChannel.COLLECTION.emptyKey)
        for (c in listOf(FeedChannel.ALL, FeedChannel.MOMENT, FeedChannel.THREAD, FeedChannel.RECORD)) assertEquals(CommunityText.EMPTY, c.emptyKey)
    }

    @Test
    fun `kind tags show for non-moment posts only and reuse channel words`() {
        assertNull(PostKindTag.of("moment"))
        assertNull(PostKindTag.of("ticket"))
        assertNull(PostKindTag.of(""))
        assertNull(PostKindTag.of("THREAD"), "未知写法不猜")
        assertEquals(CommunityText.CHANNEL_THREAD, PostKindTag.of("thread")!!.labelKey)
        assertEquals(CommunityText.CHANNEL_COMMISSION, PostKindTag.of("commission")!!.labelKey)
        assertEquals(CommunityText.CHANNEL_COLLECTION, PostKindTag.of("collection")!!.labelKey)
        assertEquals(CommunityText.CHANNEL_RECORD, PostKindTag.of("record")!!.labelKey)
        assertEquals(listOf(PostKindTag.COMMISSION), PostKindTag.entries.filter { it.warm }, "只有委托用暖色")
    }

    @Test
    fun `wheel input accumulates on the target and is clamped to the range`() {
        val s = SmoothScroll()
        s.setMax(100.0)
        s.scrollBy(45.0); s.scrollBy(45.0)
        assertEquals(90.0, s.target)
        assertEquals(0.0, s.current, "目标先变，显示值逐帧逼近")
        s.scrollBy(45.0)
        assertEquals(100.0, s.target, "到底夹紧")
        s.scrollBy(-1000.0)
        assertEquals(0.0, s.target, "到顶夹紧")
        assertEquals(135.0, SmoothScroll.WHEEL_STEP * 3)
        assertTrue(SmoothScroll.WHEEL_STEP in 40.0..50.0)
    }

    @Test
    fun `current converges to the target in about 120ms without overshoot`() {
        val s = SmoothScroll()
        s.setMax(1000.0)
        var now = 0L
        s.update(now)
        s.scrollBy(450.0)
        var last = 0.0
        while (now < 120) {
            now += 16
            s.update(now)
            assertTrue(s.current >= last, "单调逼近")
            assertTrue(s.current <= s.target, "不越过目标")
            last = s.current
        }
        assertTrue(450.0 - s.current < 5.0, "约 120ms 基本到位，还差 ${450.0 - s.current}")
        repeat(10) { now += 16; s.update(now) }
        assertEquals(450.0, s.current, "最终精确停在目标")
        assertFalse(s.update(now + 16))
    }

    @Test
    fun `shrinking content or jumping never leaves the range`() {
        val s = SmoothScroll()
        s.setMax(500.0)
        s.jumpTo(480.0)
        assertEquals(480.0, s.current)
        s.setMax(200.0)
        assertEquals(200.0, s.target); assertEquals(200.0, s.current, "内容变短时立即夹回，不回弹")
        s.setMax(-50.0)
        assertEquals(0.0, s.max); assertEquals(0.0, s.current)
        s.jumpTo(99.0)
        assertEquals(0.0, s.current)
        // 一帧间隔过长（卡顿）也不越界
        s.setMax(300.0); s.update(0); s.scrollBy(300.0); s.update(10_000)
        assertEquals(300.0, s.current)
    }

    @Test
    fun `near end uses the target so smoothing does not retrigger loading`() {
        val s = SmoothScroll()
        s.setMax(1000.0)
        assertFalse(s.nearEnd(60.0))
        s.scrollBy(950.0)
        assertTrue(s.nearEnd(60.0), "目标到底即可触发，不等动画")
        assertEquals(0.0, s.current)
        val short = SmoothScroll()
        short.setMax(0.0)
        assertTrue(short.nearEnd(60.0), "内容不足一屏也算到底")
    }
}
