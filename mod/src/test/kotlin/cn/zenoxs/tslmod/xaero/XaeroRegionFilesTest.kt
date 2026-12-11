package cn.zenoxs.tslmod.xaero

import cn.zenoxs.tslmod.xaero.XaeroTestZips.region
import cn.zenoxs.tslmod.xaero.XaeroTestZips.zip
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir

class XaeroRegionFilesTest {
    @TempDir
    lateinit var dir: Path

    private val pos = RegionPos(-3, 107)

    @Test
    fun `file names come only from integer coordinates`() {
        assertEquals("-3_107.zip", XaeroRegionFiles.fileName(pos))
        assertEquals(".tsl-sync--3_107.tmp", XaeroRegionFiles.tempName(pos))
        // Xaero 的区域探测正则 ^(-?\d+)_(-?\d+)\.(zip|xaero)$ 不会把临时文件与元数据当成区域
        val xaero = Regex("^(-?\\d+)_(-?\\d+)\\.(zip|xaero)$")
        assertFalse(xaero.matches(XaeroRegionFiles.tempName(pos)))
        assertFalse(xaero.matches(XaeroSyncMetadata.FILE_NAME))
    }

    @Test
    fun `valid region zip passes`() {
        val temp = XaeroRegionFiles.writeTemp(dir.resolve("new/sub"), pos, region())
        assertNotNull(temp)
        assertEquals(dir.resolve("new/sub/.tsl-sync--3_107.tmp"), temp)
    }

    @Test
    fun `invalid archives are rejected and temp removed`() {
        val bad = listOf(
            byteArrayOf(),
            "not a zip".encodeToByteArray(),
            zip("other.bin" to byteArrayOf(1)),
            zip(XaeroRegionFiles.REGION_ENTRY to byteArrayOf()),
            zip(XaeroRegionFiles.REGION_ENTRY to byteArrayOf(1), "../evil" to byteArrayOf(1)),
            zip(XaeroRegionFiles.REGION_ENTRY to byteArrayOf(1), "/abs" to byteArrayOf(1)),
            zip(*Array(XaeroRegionFiles.MAX_ENTRIES + 1) { "e$it" to byteArrayOf(1) }),
            region().copyOf(200), // 截断
        )
        for (bytes in bad) {
            assertNull(XaeroRegionFiles.writeTemp(dir, pos, bytes))
            assertFalse(Files.exists(dir.resolve(XaeroRegionFiles.tempName(pos))))
        }
        assertNull(XaeroRegionFiles.writeTemp(dir, pos, ByteArray((XaeroRegionFiles.MAX_ZIP_BYTES + 1).toInt())))
    }

    @Test
    fun `zip bombs exceeding the inflated limit are rejected`() {
        val file = dir.resolve("bomb.zip")
        ZipOutputStream(Files.newOutputStream(file)).use { zip ->
            zip.setLevel(9)
            zip.putNextEntry(ZipEntry(XaeroRegionFiles.REGION_ENTRY))
            val chunk = ByteArray(1024 * 1024)
            repeat((XaeroRegionFiles.MAX_ENTRY_BYTES / chunk.size).toInt() + 1) { zip.write(chunk) }
            zip.closeEntry()
        }
        assertTrue(Files.size(file) < XaeroRegionFiles.MAX_ZIP_BYTES)
        assertFalse(XaeroRegionFiles.validZip(file))
    }

    @Test
    fun `commit atomically replaces target and sets mtime`() {
        Files.writeString(dir.resolve(XaeroRegionFiles.fileName(pos)), "old")
        val bytes = region(seed = 7)
        val temp = XaeroRegionFiles.writeTemp(dir, pos, bytes)!!
        val written = XaeroRegionFiles.commit(temp, dir, pos, 1_796_845_000_000L)
        val target = dir.resolve(XaeroRegionFiles.fileName(pos))
        assertArrayEquals(bytes, Files.readAllBytes(target))
        assertEquals(1_796_845_000_000L, Files.getLastModifiedTime(target).toMillis())
        assertEquals(LocalRegion(1_796_845_000_000L, bytes.size.toLong()), written)
        assertEquals(written, XaeroRegionFiles.localState(dir, pos))
        assertFalse(Files.exists(temp))
        Files.list(dir).use { files -> assertEquals(listOf(XaeroRegionFiles.fileName(pos)), files.map { it.fileName.toString() }.toList()) }
    }

    @Test
    fun `publishNew never clobbers a file created meanwhile`() {
        val bytes = region(seed = 3)
        val temp = XaeroRegionFiles.writeTemp(dir, pos, bytes)!!
        Files.writeString(dir.resolve(XaeroRegionFiles.fileName(pos)), "player")
        assertNull(XaeroRegionFiles.publishNew(temp, dir, pos, 5000))
        assertEquals("player", Files.readString(dir.resolve(XaeroRegionFiles.fileName(pos))))
        assertFalse(Files.exists(temp))

        Files.delete(dir.resolve(XaeroRegionFiles.fileName(pos)))
        val again = XaeroRegionFiles.writeTemp(dir, pos, bytes)!!
        assertEquals(LocalRegion(5000, bytes.size.toLong()), XaeroRegionFiles.publishNew(again, dir, pos, 5000))
        assertArrayEquals(bytes, Files.readAllBytes(dir.resolve(XaeroRegionFiles.fileName(pos))))
        assertFalse(Files.exists(again))
    }

    @Test
    fun `never overwrites directories`() {
        Files.createDirectories(dir.resolve(XaeroRegionFiles.fileName(pos)))
        assertTrue(XaeroRegionFiles.targetBlocked(dir, pos))
        assertNull(XaeroRegionFiles.localState(dir, pos))
        val temp = XaeroRegionFiles.writeTemp(dir, pos, region())!!
        assertThrows(IOException::class.java) { XaeroRegionFiles.commit(temp, dir, pos, 1000) }
        assertTrue(Files.isDirectory(dir.resolve(XaeroRegionFiles.fileName(pos))))
        assertFalse(Files.exists(temp))
    }

    @EnabledOnOs(OS.LINUX, OS.MAC)
    @Test
    fun `symlinked targets and temps are refused`() {
        val outside = Files.writeString(dir.resolve("outside.txt"), "keep")
        val folder = Files.createDirectories(dir.resolve("map"))
        Files.createSymbolicLink(folder.resolve(XaeroRegionFiles.fileName(pos)), outside)
        assertTrue(XaeroRegionFiles.targetBlocked(folder, pos))
        Files.createSymbolicLink(folder.resolve(XaeroRegionFiles.tempName(pos)), outside)
        assertNull(XaeroRegionFiles.writeTemp(folder, pos, region()))
        assertEquals("keep", Files.readString(outside))
    }

    @Test
    fun `metadata round trips and tolerates damage`() {
        val meta = XaeroSyncMetadata.load(dir)
        assertEquals(0, meta.size)
        meta.put("tsl_main", "overworld", pos, SyncedRecord(5, 5000, 10))
        meta.put("tsl_main", "the_nether", pos, SyncedRecord(6, 6000, 11))
        meta.save(dir)
        val back = XaeroSyncMetadata.load(dir)
        assertEquals(SyncedRecord(5, 5000, 10), back.get("tsl_main", "overworld", pos))
        assertEquals(SyncedRecord(6, 6000, 11), back.get("tsl_main", "the_nether", pos))
        assertNull(back.get("other", "overworld", pos))
        for (bad in listOf("", "{", "[]", """{"v":2,"regions":{}}""")) {
            Files.writeString(dir.resolve(XaeroSyncMetadata.FILE_NAME), bad)
            assertEquals(0, XaeroSyncMetadata.load(dir).size)
        }
        Files.writeString(dir.resolve(XaeroSyncMetadata.FILE_NAME), """{"v":1,"regions":{"../x/y/1_1":{"t":1,"m":1,"s":1},"a/b/1_1":{"t":1,"m":2,"s":3},"a/b/2_2":{"t":"x"}}}""")
        val partial = XaeroSyncMetadata.load(dir)
        assertEquals(1, partial.size)
        assertEquals(SyncedRecord(1, 2, 3), partial.get("a", "b", RegionPos(1, 1)))
    }
}
