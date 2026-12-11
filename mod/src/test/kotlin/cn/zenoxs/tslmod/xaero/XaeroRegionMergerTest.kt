package cn.zenoxs.tslmod.xaero

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class XaeroRegionMergerTest {
    @TempDir
    lateinit var dir: Path

    @Test
    fun `merges missing chunks from v7_8 remote into v8_8 local and upgrades block NBT keys`() {
        val localFile = dir.resolve("-2_1.zip")
        // 本地 MC 26.3（v8.8）：仅含玩家脚下的 (0,0) 区块，使用小写 id / properties
        val localZip = buildXaeroZip(
            major = 8,
            minor = 8,
            chunks = mapOf(
                (0 to 0) to SampleTile(
                    blockName = "minecraft:oak_log",
                    props = mapOf("axis" to "y"),
                    height = 70,
                    biome = "minecraft:forest",
                    overlayBlock = "minecraft:water",
                    topHeight = 73,
                ),
            ),
        )
        Files.write(localFile, localZip)
        assertEquals(1, XaeroRegionMerger.countChunks(localFile))

        // 服务端（v7.8）：含 (0,0) 旧版方块 + 本地缺失的 (1,0) 与 (31,31)，使用大写 Name / Properties
        val remoteZip = buildXaeroZip(
            major = 7,
            minor = 8,
            chunks = mapOf(
                (0 to 0) to SampleTile(
                    blockName = "minecraft:dirt",
                    props = emptyMap(),
                    height = 64,
                    biome = "minecraft:plains",
                ),
                (1 to 0) to SampleTile(
                    blockName = "minecraft:spruce_log",
                    props = mapOf("axis" to "z"),
                    height = 82,
                    biome = "minecraft:taiga",
                    overlayBlock = "minecraft:blue_stained_glass",
                    topHeight = 85,
                ),
                (31 to 31) to SampleTile(
                    blockName = "minecraft:grass_block",
                    props = emptyMap(),
                    height = -20,
                    biome = "minecraft:plains",
                ),
            ),
        )

        val outcome = XaeroRegionMerger.mergeMissingChunks(localFile, remoteZip)
        assertTrue(outcome is XaeroRegionMerger.MergeOutcome.Merged)
        val merged = outcome as XaeroRegionMerger.MergeOutcome.Merged
        assertEquals(2, merged.addedChunks)

        val outFile = dir.resolve("merged.zip")
        Files.write(outFile, merged.zipBytes)
        assertEquals(3, XaeroRegionMerger.countChunks(outFile))

        // 验证输出保持 v8.8，(0,0) 保留本地 oak_log，(1,0) 补入 spruce_log 且 Name/Properties 已升为 id/properties
        val raw = extractRegionXaero(merged.zipBytes)
        val din = DataInputStream(ByteArrayInputStream(raw))
        assertEquals(0xFF, din.read())
        val version = din.readInt()
        assertEquals(8, version ushr 16)
        assertEquals(8, version and 0xFFFF)

        val text = String(raw, Charsets.ISO_8859_1)
        assertTrue("minecraft:oak_log" in text, "本地已探索区块应完整保留")
        assertTrue("minecraft:dirt" !in text, "本地已有区块绝不应被服务端覆盖")
        assertTrue("minecraft:spruce_log" in text, "本地缺失区块应从服务端补齐")
        assertTrue("minecraft:blue_stained_glass" in text, "叠加层方块应一并补齐")
        assertTrue("id" in text && "properties" in text, "v8.8 输出应使用小写 id/properties")
        assertTrue("Name" !in text && "Properties" !in text, "v8.8 输出不应残留 v7 大写 Name/Properties")
    }

    @Test
    fun `merges v7_8 remote into v7_8 local keeping v7_8 header and uppercase keys`() {
        val localFile = dir.resolve("0_0.zip")
        Files.write(
            localFile,
            buildXaeroZip(
                major = 7,
                minor = 8,
                chunks = mapOf((2 to 3) to SampleTile("minecraft:stone", emptyMap(), 64, "minecraft:plains")),
            ),
        )
        val remoteZip = buildXaeroZip(
            major = 7,
            minor = 8,
            chunks = mapOf(
                (2 to 3) to SampleTile("minecraft:sand", emptyMap(), 63, "minecraft:desert"),
                (4 to 5) to SampleTile("minecraft:oak_stairs", mapOf("facing" to "north"), 70, "minecraft:forest"),
            ),
        )

        val outcome = XaeroRegionMerger.mergeMissingChunks(localFile, remoteZip)
        assertTrue(outcome is XaeroRegionMerger.MergeOutcome.Merged)
        val merged = outcome as XaeroRegionMerger.MergeOutcome.Merged
        assertEquals(1, merged.addedChunks)

        val raw = extractRegionXaero(merged.zipBytes)
        val din = DataInputStream(ByteArrayInputStream(raw))
        assertEquals(0xFF, din.read())
        assertEquals((7 shl 16) or 8, din.readInt())
        val text = String(raw, Charsets.ISO_8859_1)
        assertTrue("Name" in text && "Properties" in text)
        assertTrue("minecraft:stone" in text && "minecraft:oak_stairs" in text && "minecraft:sand" !in text)
    }

    @Test
    fun `returns AlreadyComplete when local already contains every remote chunk`() {
        val localFile = dir.resolve("1_1.zip")
        val same = buildXaeroZip(
            major = 8,
            minor = 8,
            chunks = mapOf((0 to 0) to SampleTile("minecraft:stone", emptyMap(), 64, "minecraft:plains")),
        )
        Files.write(localFile, same)
        assertEquals(
            XaeroRegionMerger.MergeOutcome.AlreadyComplete,
            XaeroRegionMerger.mergeMissingChunks(localFile, same),
        )
    }

    @Test
    fun `rejects non-xaero or unsupported versions safely`() {
        val dummy = dir.resolve("dummy.zip")
        Files.writeString(dummy, "player")
        assertNull(XaeroRegionMerger.countChunks(dummy))
        assertEquals(XaeroRegionMerger.MergeOutcome.Unsupported, XaeroRegionMerger.mergeMissingChunks(dummy, XaeroTestZips.region(1)))

        val oldVersion = dir.resolve("old.zip")
        Files.write(oldVersion, buildXaeroZip(major = 6, minor = 7, chunks = emptyMap()))
        assertNull(XaeroRegionMerger.countChunks(oldVersion))
    }

    // ---- 合成合法 Xaero v7.8 / v8.8 region.xaero ZIP ----

    companion object {
        data class SampleTile(
            val blockName: String,
            val props: Map<String, String> = emptyMap(),
            val height: Int = 64,
            val biome: String? = "minecraft:plains",
            val overlayBlock: String? = null,
            val topHeight: Int = height,
        )

        fun buildXaeroZip(major: Int, minor: Int, chunks: Map<Pair<Int, Int>, SampleTile>): ByteArray {
            val bos = ByteArrayOutputStream()
            ZipOutputStream(bos).use { zip ->
                zip.putNextEntry(ZipEntry(XaeroRegionFiles.REGION_ENTRY).apply { time = 0 })
                val out = DataOutputStream(zip)
                out.writeByte(0xFF)
                out.writeInt((major shl 16) or minor)
                val blocks = LinkedHashMap<Pair<String, Map<String, String>>, Int>()
                val biomes = LinkedHashMap<String, Int>()
                for (cx in 0..7) {
                    for (cz in 0..7) {
                        val any = (0..3).any { tx -> (0..3).any { tz -> (cx * 4 + tx to cz * 4 + tz) in chunks } }
                        if (!any) continue
                        out.writeByte((cx shl 4) or cz)
                        for (tx in 0..3) {
                            for (tz in 0..3) {
                                val tile = chunks[cx * 4 + tx to cz * 4 + tz]
                                if (tile == null) {
                                    out.writeInt(-1)
                                    continue
                                }
                                repeat(256) {
                                    writeSamplePixel(out, major, tile, blocks, biomes)
                                }
                                out.writeByte(0)
                                out.writeInt(Int.MAX_VALUE)
                                out.writeByte(0)
                            }
                        }
                    }
                }
                out.flush()
                zip.closeEntry()
            }
            return bos.toByteArray()
        }

        private fun writeSamplePixel(
            out: DataOutputStream,
            major: Int,
            tile: SampleTile,
            blocks: MutableMap<Pair<String, Map<String, String>>, Int>,
            biomes: MutableMap<String, Int>,
        ) {
            val isGrass = tile.blockName == "minecraft:grass_block" && tile.props.isEmpty()
            val hasOverlay = tile.overlayBlock != null
            val hasTop = hasOverlay && tile.topHeight in 0..255 && tile.topHeight != tile.height
            val blockKey = tile.blockName to tile.props
            val newBlock = !isGrass && blockKey !in blocks
            val newBiome = tile.biome != null && tile.biome !in biomes

            var params = 0
            if (!isGrass) params = params or 1
            if (hasOverlay) params = params or 2
            params = params or ((tile.height and 0xFF) shl 12)
            params = params or (((tile.height shr 8) and 0xF) shl 25)
            if (tile.biome != null) params = params or (1 shl 20)
            if (newBlock) params = params or (1 shl 21)
            if (newBiome) params = params or (1 shl 22)
            if (hasTop) params = params or (1 shl 24)
            out.writeInt(params)

            if (!isGrass) writeBlock(out, major, blockKey, newBlock, blocks)
            if (hasTop) out.writeByte(tile.topHeight)
            if (hasOverlay) {
                out.writeByte(1)
                val oName = tile.overlayBlock
                val water = oName == "minecraft:water"
                val oKey = oName to emptyMap<String, String>()
                val newO = !water && oKey !in blocks
                var op = (2 shl 11)
                if (!water) op = op or 1
                if (newO) op = op or (1 shl 10)
                out.writeInt(op)
                if (!water) writeBlock(out, major, oKey, newO, blocks)
            }
            if (tile.biome != null) {
                if (newBiome) {
                    biomes[tile.biome] = biomes.size
                    out.writeUTF(tile.biome)
                } else {
                    out.writeInt(biomes.getValue(tile.biome))
                }
            }
        }

        private fun writeBlock(
            out: DataOutputStream,
            major: Int,
            key: Pair<String, Map<String, String>>,
            isNew: Boolean,
            blocks: MutableMap<Pair<String, Map<String, String>>, Int>,
        ) {
            if (!isNew) {
                out.writeInt(blocks.getValue(key))
                return
            }
            blocks[key] = blocks.size
            val nameKey = if (major >= 8) "id" else "Name"
            val propsKey = if (major >= 8) "properties" else "Properties"
            out.writeByte(10)
            out.writeUTF("")
            out.writeByte(8)
            out.writeUTF(nameKey)
            out.writeUTF(key.first)
            if (key.second.isNotEmpty()) {
                out.writeByte(10)
                out.writeUTF(propsKey)
                for ((k, v) in key.second) {
                    out.writeByte(8)
                    out.writeUTF(k)
                    out.writeUTF(v)
                }
                out.writeByte(0)
            }
            out.writeByte(0)
        }

        private fun extractRegionXaero(zipBytes: ByteArray): ByteArray {
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                while (true) {
                    val e = zis.nextEntry ?: error("missing region.xaero")
                    if (e.name == XaeroRegionFiles.REGION_ENTRY) return zis.readBytes()
                }
            }
        }
    }
}
