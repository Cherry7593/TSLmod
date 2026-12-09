package cn.zenoxs.tslmod.xaero

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class XaeroBucketIndexTest {
    private val bucket = RegionPos(6, 6)
    private val sample = """{"v":1,"dim":"overworld","bx":6,"bz":6,"regions":{"107_107":{"t":1796845000,"s":142310},"96_111":{"t":5,"s":1}}}"""

    private fun parse(json: String, dim: String = "overworld", b: RegionPos = bucket) = XaeroBucketIndex.parse(json.encodeToByteArray(), dim, b)

    @Test
    fun `parses the documented example`() {
        val index = parse(sample)!!
        assertEquals(RemoteRegion(1796845000, 142310), index.regions[RegionPos(107, 107)])
        assertEquals(1_796_845_000_000L, index.regions[RegionPos(107, 107)]!!.mtimeMs)
        assertEquals(2, index.regions.size)
        assertEquals(0, parse("""{"v":1,"dim":"overworld","bx":6,"bz":6,"regions":{}}""")!!.regions.size)
        // 允许未来字段
        assertEquals(1, parse("""{"v":1,"dim":"overworld","bx":6,"bz":6,"gen":"x","regions":{"100_100":{"t":1,"s":2,"h":"abc"}}}""")!!.regions.size)
    }

    @Test
    fun `negative buckets use floor division`() {
        val index = parse("""{"v":1,"dim":"the_nether","bx":-1,"bz":-1,"regions":{"-1_-16":{"t":1,"s":1}}}""", "the_nether", RegionPos(-1, -1))
        assertEquals(setOf(RegionPos(-1, -16)), index!!.regions.keys)
    }

    @Test
    fun `rejects mismatched or unsafe indexes`() {
        val bad = listOf(
            sample.replace("\"v\":1", "\"v\":2"),
            sample.replace("\"overworld\"", "\"the_end\""),
            sample.replace("\"bx\":6", "\"bx\":5"),
            sample.replace("\"107_107\"", "\"300_107\""), // 不属于本桶
            sample.replace("\"107_107\"", "\"../x\""),
            sample.replace("142310", "${XaeroRegionFiles.MAX_ZIP_BYTES + 1}"),
            sample.replace("142310", "0"),
            sample.replace("1796845000", "-1"),
            sample.replace("{\"t\":5,\"s\":1}", "{\"t\":5}"),
            sample.replace("{\"t\":5,\"s\":1}", "{\"t\":5,\"s\":1,\"s\":2}"),
            "{}", "[]", "",
        )
        bad.forEach { assertNull(parse(it), it) }
    }

    @Test
    fun `cache honours ttl and short missing ttl`() {
        val cache = XaeroBucketCache(ttlMs = 1000, missingTtlMs = 100)
        val key = XaeroBucketCache.Key("overworld", bucket)
        val missing = XaeroBucketCache.Key("overworld", RegionPos(0, 0))
        val index = parse(sample)!!
        cache.putPresent(key, index, 0)
        cache.putMissing(missing, 0)
        assertEquals(XaeroBucketCache.Entry.Present(index), cache.get(key, 999))
        assertEquals(XaeroBucketCache.Entry.Missing, cache.get(missing, 99))
        assertNull(cache.get(missing, 100))
        assertNull(cache.get(key, 1000))
        cache.putPresent(key, index, 0)
        cache.invalidate(key)
        assertNull(cache.get(key, 1))
    }

    @Test
    fun `backoff grows exponentially and resets on success`() {
        val backoff = XaeroBackoff(baseMs = 100, maxMs = 1000)
        assertTrue(backoff.allowed("k", 0))
        assertEquals(100, backoff.failure("k", 0))
        assertFalse(backoff.allowed("k", 99))
        assertTrue(backoff.allowed("k", 100))
        assertEquals(200, backoff.failure("k", 100))
        assertEquals(400, backoff.failure("k", 300))
        assertEquals(800, backoff.failure("k", 700))
        assertEquals(1000, backoff.failure("k", 1500))
        repeat(100) { backoff.failure("k", 0) }
        assertEquals(1000, backoff.failure("k", 0))
        assertTrue(backoff.allowed("other", 0))
        backoff.success("k")
        assertTrue(backoff.allowed("k", 0))
    }
}
