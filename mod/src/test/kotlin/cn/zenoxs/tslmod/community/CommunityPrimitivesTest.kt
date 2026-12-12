package cn.zenoxs.tslmod.community

import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CompletableFuture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** requestId、multipart 转义、相对时间、排版、分页、LRU、下载闸门与请求作用域。 */
class CommunityPrimitivesTest {
    @Test
    fun `request ids match the contract pattern and are unique`() {
        val ids = (1..500).map { RequestIds.generate("c") }
        ids.forEach { assertTrue(RequestIds.PATTERN.matches(it), it); assertTrue(it.length in 8..64) }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(RequestIds.generate("p").startsWith("p-"))
        assertThrows(IllegalArgumentException::class.java) { RequestIds.generate("bad-prefix") }
        assertFalse(RequestIds.PATTERN.matches("short"))
        assertFalse(RequestIds.PATTERN.matches("a".repeat(65)))
        assertFalse(RequestIds.PATTERN.matches("has space!"))
    }

    @Test
    fun `submit key reuses the id for retries of the same content`() {
        var n = 0
        val key = SubmitKey { "c-generated${++n}" }
        val first = key.idFor("评论" to null)
        assertEquals(first, key.idFor("评论" to null), "超时重试要复用同一个 requestId")
        val changed = key.idFor("改过的评论" to null)
        assertNotEquals(first, changed)
        key.settle()
        assertNotEquals(changed, key.idFor("改过的评论" to null), "成功后同样内容也是新的一条")
    }

    @Test
    fun `multipart quoting strips line breaks and escapes quotes`() {
        assertEquals("a%22b%5Cc", MultipartBody.quote("a\"b\\c"))
        assertEquals("ab", MultipartBody.quote("a\r\nb"))
        val body = MultipartBody.Builder("B").text("content", "x").file("images", "a\"\r\n.png", "image/png\r\nX: y", byteArrayOf(1, 2)).build()
        val text = String(body.toByteArray(), Charsets.ISO_8859_1)
        assertTrue(text.contains("filename=\"a%22.png\"\r\nContent-Type: image/pngX: y\r\n\r\n"))
        assertThrows(IllegalArgumentException::class.java) { MultipartBody.Builder("bad boundary\r\n") }
        assertTrue(MultipartBody.randomBoundary().length in 1..70)
    }

    @Test
    fun `relative time tiers`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val base = Instant.parse("2026-12-13T05:09:00.000Z")
        fun at(seconds: Long) = CommunityText.relativeTime("2026-12-13T05:09:00.000Z", base.toEpochMilli() + seconds * 1000, zone)
        assertEquals(UiText.key(CommunityText.TIME_JUST_NOW), at(-30))
        assertEquals(UiText.key(CommunityText.TIME_JUST_NOW), at(59))
        assertEquals(UiText.key(CommunityText.TIME_MINUTES, 1L), at(60))
        assertEquals(UiText.key(CommunityText.TIME_MINUTES, 59L), at(3599))
        assertEquals(UiText.key(CommunityText.TIME_HOURS, 1L), at(3600))
        assertEquals(UiText.key(CommunityText.TIME_HOURS, 23L), at(86_399))
        assertEquals(UiText.key(CommunityText.TIME_DAYS, 1L), at(86_400))
        assertEquals(UiText.key(CommunityText.TIME_DAYS, 30L), at(30 * 86_400L))
        assertEquals(UiText.Raw("2026-12-13"), at(30 * 86_400L + 1))
        // 超过 30 天按本地时区显示日期
        assertEquals(UiText.Raw("2026-01-01"),
            CommunityText.relativeTime("2025-12-31T16:30:00Z", base.toEpochMilli(), zone))
        assertEquals(UiText.Raw("not-a-date"), CommunityText.relativeTime("not-a-date-at-all", base.toEpochMilli(), zone))
    }

    private val mono: (Int) -> Int = { cp -> if (cp >= 0x2E80) 9 else 6 }

    @Test
    fun `wrapping keeps newlines, breaks CJK anywhere and latin at spaces`() {
        assertEquals(listOf("今天的", "日落"), CommunityTextLayout.wrap("今天的日落", 27, mono))
        assertEquals(listOf("hello", "world"), CommunityTextLayout.wrap("hello world", 40, mono))
        assertEquals(listOf("abcdef", "ghij"), CommunityTextLayout.wrap("abcdefghij", 36, mono))
        assertEquals(listOf("第一行", "", "第三行"), CommunityTextLayout.wrap("第一行\r\n\n第三行", 100, mono))
        assertEquals(listOf("hi 你好"), CommunityTextLayout.wrap("hi\t你好\u0007", 100, mono))
        assertEquals(listOf("&c红字"), CommunityTextLayout.wrap("\u00a7c红字", 100, mono), "不解释 MC 格式代码")
        assertEquals(listOf("a b你", "好"), CommunityTextLayout.wrap("a b你好", 30, mono))
        assertEquals(listOf("ab", "cdef"), CommunityTextLayout.wrap("ab cdef", 30, mono))
        for (line in CommunityTextLayout.wrap("Minecraft 的日落真好看 sunset is beautiful 截图分享".repeat(5), 80, mono)) {
            assertTrue(CommunityTextLayout.widthOf(line, mono) <= 80, line)
        }
    }

    @Test
    fun `ellipsize and clamp`() {
        assertEquals("短", CommunityTextLayout.ellipsize("短", 50, mono))
        val cut = CommunityTextLayout.ellipsize("一二三四五六七八", 40, mono)
        assertTrue(cut.endsWith("…")); assertTrue(CommunityTextLayout.widthOf(cut, mono) <= 40)
        assertEquals("", CommunityTextLayout.ellipsize("一二三", 5, mono))
        assertEquals(listOf("1", "2") to true, CommunityTextLayout.clamp(listOf("1", "2", "3"), 2))
        assertEquals(listOf("1") to false, CommunityTextLayout.clamp(listOf("1"), 2))
    }

    @Test
    fun `paged list dedupes, ignores stale generations and tracks exhaustion`() {
        val list = PagedList<Pair<String, Int>> { it.first }
        val first = list.begin(reset = true)!!
        assertNull(list.begin(reset = false), "加载中不重复翻页")
        list.onPage(first, Page(listOf("1" to 0, "2" to 0), "c1"))
        assertTrue(list.canLoadMore)
        val second = list.begin(reset = false)!!
        assertEquals("c1", second.cursor)
        // 刷新：旧一代结果作废
        val refresh = list.begin(reset = true)!!
        list.onPage(second, Page(listOf("3" to 0), "c2"))
        assertTrue(list.items.isEmpty())
        list.onPage(refresh, Page(listOf("1" to 0), "c1"))
        val next = list.begin(reset = false)!!
        list.onPage(next, Page(listOf("1" to 9, "4" to 0), null))
        assertEquals(listOf("1" to 0, "4" to 0), list.items)
        assertTrue(list.exhausted); assertFalse(list.canLoadMore)
        assertNull(list.begin(reset = false))
        list.update("4") { it.copy(second = 5) }
        assertEquals("4" to 5, list.items.last())
        list.remove("1")
        assertEquals(listOf("4" to 5), list.items)

        // 退出登录：清空且在途结果作废，不残留「加载中」
        val inFlight = list.begin(reset = true)!!
        list.clear()
        assertFalse(list.loading); assertFalse(list.loaded); assertTrue(list.items.isEmpty())
        list.onPage(inFlight, Page(listOf("9" to 0), null))
        assertTrue(list.items.isEmpty())

        val failing = PagedList<String> { it }
        val r = failing.begin(reset = true)!!
        failing.onError(r, UiText.key(CommunityText.ERROR_NETWORK))
        assertEquals(UiText.key(CommunityText.ERROR_NETWORK), failing.error)
        assertFalse(failing.loading)
    }

    @Test
    fun `lru budget evicts least recently used by cost and count`() {
        val lru = LruBudget<String>(maxCost = 100, maxEntries = 3)
        assertTrue(lru.put("a", 40).isEmpty())
        assertTrue(lru.put("b", 40).isEmpty())
        lru.touch("a")
        assertEquals(listOf("b"), lru.put("c", 40))
        assertEquals(80, lru.totalCost)
        lru.put("d", 10); lru.touch("a")
        assertEquals(listOf("c"), lru.put("e", 10), "条数上限")
        assertEquals(setOf("a", "d", "e"), setOf("a", "d", "e").filter { it in lru }.toSet())
        assertEquals(listOf("a", "d", "e"), lru.put("huge", 500).sorted(), "单张超预算时只留它自己")
        assertEquals(1, lru.size)
        assertTrue(lru.remove("huge")); assertEquals(0, lru.totalCost)
    }

    @Test
    fun `lifo gate caps concurrency and runs newest first`() {
        val gate = LifoGate(2)
        val started = ArrayList<Int>()
        val futures = (0 until 5).map { CompletableFuture<Unit>() }
        val cancelLast = futures.mapIndexed { i, f -> gate.submit { synchronized(started) { started += i }; f } }.last()
        assertEquals(listOf(0, 1), started)
        assertEquals(2, gate.active); assertEquals(3, gate.queued)
        cancelLast()
        futures[0].complete(Unit)
        assertEquals(listOf(0, 1, 3), started, "后进先出，已取消的不再启动")
        futures[1].complete(Unit); futures[3].complete(Unit)
        assertEquals(listOf(0, 1, 3, 2), started)
        futures[2].complete(Unit)
        assertEquals(0, gate.active); assertEquals(0, gate.queued)
    }

    @Test
    fun `request scope cancels in-flight futures and later ones immediately`() {
        val scope = RequestScope()
        val a = CompletableFuture<Int>()
        val done = CompletableFuture<Int>()
        scope.track(a); scope.track(done)
        done.complete(1)
        assertEquals(1, scope.pending)
        scope.cancel()
        assertTrue(a.isCancelled)
        val late = CompletableFuture<Int>()
        scope.track(late)
        assertTrue(late.isCancelled)
        assertTrue(scope.cancelled)
    }
}
