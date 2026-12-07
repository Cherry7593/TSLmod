package cn.zenoxs.tslmod.beacon

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BeaconTerrainCacheTest {
    private fun pixels(seed: Int) = IntArray(BeaconTerrainCache.PIXELS) { (0xFF shl 24) or (seed * 31 + it) }

    @Test fun `binary round trip keeps pixels and LRU order`() {
        val cache = BeaconTerrainCache()
        cache.put(0, 0, pixels(1)); cache.put(-5, 7, pixels(2)); cache.put(Int.MAX_VALUE, Int.MIN_VALUE, pixels(3))
        cache.get(0, 0) // 最近使用
        val bytes = cache.encode()
        assertFalse(cache.dirty)
        assertEquals(12 + 3 * (8 + 256) + 8, bytes.size)
        val back = BeaconTerrainCache.decode(bytes)!!
        assertEquals(3, back.size); assertFalse(back.dirty)
        assertArrayEquals(pixels(2), back.peek(-5, 7)); assertArrayEquals(pixels(3), back.peek(Int.MAX_VALUE, Int.MIN_VALUE))
        assertEquals(listOf(-5 to 7, Int.MAX_VALUE to Int.MIN_VALUE, 0 to 0), back.keysOldestFirst())
        assertNull(back.peek(1, 1)); assertFalse(back.contains(1, 1))
    }

    @Test fun `corrupt magic version length or checksum is rejected`() {
        val cache = BeaconTerrainCache().apply { put(1, 2, pixels(4)) }
        val good = cache.encode()
        assertNotNull(BeaconTerrainCache.decode(good))
        fun flipped(at: Int) = good.copyOf().also { it[at] = (it[at].toInt() xor 0x01).toByte() }
        assertNull(BeaconTerrainCache.decode(flipped(0)))        // 魔数
        assertNull(BeaconTerrainCache.decode(flipped(7)))        // 版本
        assertNull(BeaconTerrainCache.decode(flipped(40)))       // 内容（CRC 不符）
        assertNull(BeaconTerrainCache.decode(flipped(good.size - 1))) // CRC 本身
        assertNull(BeaconTerrainCache.decode(good.copyOf(good.size - 3)))
        assertNull(BeaconTerrainCache.decode(ByteArray(0)))
        assertNull(BeaconTerrainCache.decode(ByteArray(64) { 7 }))
        // 版本号不同但校验正确：同样拒绝
        val other = BeaconTerrainCache().encode()
        val body = other.copyOf(other.size - 8).also { it[7] = 2 }
        val crc = java.util.zip.CRC32().apply { update(body) }.value
        assertNull(BeaconTerrainCache.decode(body + ByteArray(8) { i -> (crc shr (56 - 8 * i)).toByte() }))
    }

    @Test fun `LRU evicts the least recently used chunk at capacity`() {
        val cache = BeaconTerrainCache(capacity = 3)
        cache.put(0, 0, pixels(0)); cache.put(1, 0, pixels(1)); cache.put(2, 0, pixels(2))
        cache.get(0, 0) // 0,0 变为最近使用
        cache.peek(1, 0) // peek 不改变次序
        cache.put(3, 0, pixels(3))
        assertEquals(3, cache.size)
        assertFalse(cache.contains(1, 0)); assertNull(cache.peek(1, 0))
        assertEquals(listOf(2 to 0, 0 to 0, 3 to 0), cache.keysOldestFirst())
        val big = BeaconTerrainCache()
        for (i in 0 until BeaconTerrainCache.DEFAULT_CAPACITY + 100) big.put(i, -i, pixels(i))
        assertEquals(BeaconTerrainCache.DEFAULT_CAPACITY, big.size)
        assertNull(big.peek(0, 0)); assertNotNull(big.peek(BeaconTerrainCache.DEFAULT_CAPACITY + 99, -(BeaconTerrainCache.DEFAULT_CAPACITY + 99)))
        // 旧文件超出新容量时按 LRU 截断
        val trimmed = BeaconTerrainCache.decode(cache.encode(), capacity = 2)!!
        assertEquals(listOf(0 to 0, 3 to 0), trimmed.keysOldestFirst())
    }

    @Test fun `unchanged writes do not mark dirty and revisions advance on change`() {
        val cache = BeaconTerrainCache()
        cache.put(0, 0, pixels(1)); val rev = cache.revision
        cache.encode()
        cache.put(0, 0, pixels(1))
        assertFalse(cache.dirty); assertEquals(rev, cache.revision)
        cache.put(0, 0, pixels(2))
        assertTrue(cache.dirty); assertEquals(rev + 1, cache.revision)
        assertThrows(IllegalArgumentException::class.java) { cache.put(0, 0, IntArray(3)) }
        val source = pixels(5); cache.put(9, 9, source); source[0] = 0
        assertNotEquals(0, cache.peek(9, 9)!![0]) // 存的是副本
    }

    @Test fun `atomic save and load recover from missing or corrupt files`(@TempDir dir: Path) {
        val file = dir.resolve("nested/cache.bin")
        assertEquals(0, BeaconTerrainCache.load(file).size)
        val cache = BeaconTerrainCache().apply { put(4, 4, pixels(9)) }
        BeaconTerrainCache.writeAtomic(file, cache.encode())
        assertFalse(Files.exists(file.resolveSibling("cache.bin.tmp")))
        assertArrayEquals(pixels(9), BeaconTerrainCache.load(file).peek(4, 4))
        BeaconTerrainCache.writeAtomic(file, BeaconTerrainCache().apply { put(5, 5, pixels(1)) }.encode())
        assertNull(BeaconTerrainCache.load(file).peek(4, 4))
        Files.write(file, byteArrayOf(1, 2, 3))
        val recovered = BeaconTerrainCache.load(file)
        assertEquals(0, recovered.size)
        Files.createDirectories(dir.resolve("dir.bin"))
        assertEquals(0, BeaconTerrainCache.load(dir.resolve("dir.bin")).size)
    }

    @Test fun `file names hash server and dimension separately`() {
        val a = BeaconTerrainCache.fileName("server:play.example.net", "minecraft:overworld")
        assertTrue(Regex("[0-9a-f]{16}_[0-9a-f]{16}\\.bin").matches(a), a)
        assertEquals(a, BeaconTerrainCache.fileName(" SERVER:play.example.net ", "minecraft:overworld"))
        val nether = BeaconTerrainCache.fileName("server:play.example.net", "minecraft:the_nether")
        assertEquals(a.substringBefore('_'), nether.substringBefore('_')); assertNotEquals(a, nether)
        assertFalse(a.contains("example"))
    }

    @Test fun `map color shading follows vanilla brightness steps`() {
        assertEquals(BeaconTerrainColor.HIGH, BeaconTerrainColor.slope(70, 69))
        assertEquals(BeaconTerrainColor.NORMAL, BeaconTerrainColor.slope(70, 70))
        assertEquals(BeaconTerrainColor.LOW, BeaconTerrainColor.slope(69, 70))
        assertEquals(0xFFFFFFFF.toInt(), BeaconTerrainColor.shade(0xFFFFFF, BeaconTerrainColor.HIGH))
        assertEquals(0xFFDCDCDC.toInt(), BeaconTerrainColor.shade(0xFFFFFF, BeaconTerrainColor.NORMAL))
        assertEquals(0xFFB4B4B4.toInt(), BeaconTerrainColor.shade(0xFFFFFF, BeaconTerrainColor.LOW))
        assertEquals(0xFF000000.toInt(), BeaconTerrainColor.shade(0, BeaconTerrainColor.HIGH))
        assertEquals(BeaconTerrainColor.HIGH, BeaconTerrainColor.waterDepth(1, 0, 0))
        assertEquals(BeaconTerrainColor.LOW, BeaconTerrainColor.waterDepth(10, 0, 0))
    }
}
