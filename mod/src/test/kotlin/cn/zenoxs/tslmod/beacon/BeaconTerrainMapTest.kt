package cn.zenoxs.tslmod.beacon

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class BeaconTerrainMapTest {
    private val cache = BeaconTerrainCache()
    private val map = BeaconTerrainMap()
    private val color = 0xFF1234AB.toInt()
    private val chunk = IntArray(64) { color }

    @Test fun bakePreservesArgbAndOrientationAndFillsGaps() {
        cache.put(-15, -5, chunk)
        cache.put(9, 19, chunk)
        cache.put(-3, 7, chunk.apply { this[2 * 8 + 5] = 0x00123456 })
        val frame = map.bake(cache, -3, 7)!!
        assertEquals(200 * 200, frame.size)
        assertEquals(color, frame.first())
        assertEquals(color, frame.last())
        assertEquals(BeaconTerrainMap.UNKNOWN_BG, frame[8])
        assertEquals(BeaconTerrainMap.UNKNOWN_BG, frame[98 * 200 + 101])
        assertEquals(color, frame[101 * 200 + 98])
        assertEquals(3 * 64 - 1, frame.count { it == color })
    }

    @Test fun onlyChangedRevisionCenterOrCacheRequiresUpload() {
        val frame = map.bake(cache, 0, 0)!!
        assertNull(map.bake(cache, 0, 0))
        cache.put(0, 0, chunk)
        assertSame(frame, map.bake(cache, 0, 0))
        cache.put(0, 0, chunk.copyOf())
        assertNull(map.bake(cache, 0, 0))
        assertSame(frame, map.bake(cache, 1, 0))
        assertEquals(color, frame[96 * 200 + 88])
        assertEquals(BeaconTerrainMap.UNKNOWN_BG, frame[96 * 200 + 96])
        assertSame(frame, map.bake(cache, 1, -1))
        assertEquals(color, frame[104 * 200 + 88])
        val other = BeaconTerrainCache().apply { put(100, 100, chunk) }
        assertEquals(cache.revision, other.revision)
        assertTrue(map.bake(other, 1, -1)!!.all { it == BeaconTerrainMap.UNKNOWN_BG })
    }

    @Test fun gridMatchesNearestSamplingAtFractionalZoomAndNegativeOrigin() {
        val edges = BeaconTerrainMap.edges(-127.7f, 205.4f)
        assertEquals(-128, edges.first())
        assertEquals(205, edges.last())
        for (x in -128 until 205) {
            val texel = ((x + 128.5) * 200 / 333).toInt()
            assertEquals(texel / 8, edges.indexOfLast { it <= x })
        }
    }

    @Test fun onlyMissingCenterIsSynchronousAndPriorityMovesExistingEntries() {
        val center = BeaconTerrainCache.key(-2, 3)
        val background = BeaconTerrainCache.key(40, 40)
        val queue = linkedSetOf(background, center, BeaconTerrainCache.key(10, 15))
        assertTrue(BeaconTerrainSampling.prioritize(queue, cache, emptyMap(), 0, -2, 3, 12) { _, _ -> true })
        assertFalse(center in queue)
        assertEquals(624 + 1, queue.size)
        assertEquals(background, queue.last())
        val distances = queue.map {
            val dx = (it shr 32).toInt() + 2
            val dz = it.toInt() - 3
            dx * dx + dz * dz
        }
        assertEquals(distances.sorted(), distances)
    }

    @Test fun cachedCenterDefersAndFreshOrUnloadedChunksAreSkipped() {
        val queue = linkedSetOf<Long>()
        val center = BeaconTerrainCache.key(0, 0)
        val fresh = BeaconTerrainCache.key(1, 0)
        cache.put(0, 0, chunk)
        cache.put(1, 0, chunk)
        val times = mapOf(center to 0L, fresh to 1L)
        assertFalse(BeaconTerrainSampling.prioritize(queue, cache, times, 1200, 0, 0, 1) { _, z -> z == 0 })
        assertEquals(listOf(center, BeaconTerrainCache.key(-1, 0)), queue.toList())
    }
}
