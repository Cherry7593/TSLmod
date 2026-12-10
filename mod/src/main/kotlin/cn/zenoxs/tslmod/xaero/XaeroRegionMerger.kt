package cn.zenoxs.tslmod.xaero

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Xaero 区域 `.zip`（`region.xaero`）的区块级（32×32 chunk）无损合并器（纯 JDK，不依赖 Minecraft / Xaero）。
 *
 * 解决“玩家刚进服 Xaero 存了一个只含脚下十几块区块、其余全黑的本地 `.zip`，导致整文件策略误判为本地更新而永久跳过”的问题：
 * - 逐区块合并：本地已探索的任何区块原样保留，绝不覆盖；本地缺失（`-1`）的区块从服务端补齐。
 * - 自动适配 MC 1.21.11–26.2（`v7.8`，`Name`/`Properties`）与 MC 26.3（`v8.8`，`id`/`properties`）之间的方块 NBT 键名，
 *   输出沿用本地文件的主版本号，避免跨版黑块。
 * - 遇到旧版、未来未知版本或损坏文件一律返回 [MergeOutcome.Unsupported] / `null`，绝不破坏玩家本地数据。
 */
object XaeroRegionMerger {
    const val MAX_CHUNKS = 1024
    private const val SUPPORTED_MINOR = 8
    private const val MIN_SUPPORTED_MAJOR = 7
    private const val MAX_SUPPORTED_MAJOR = 8
    private const val MAX_PALETTE_SIZE = 1 shl 16
    private const val MAX_NBT_DEPTH = 32
    private const val MAX_NBT_ENTRIES = 4096

    private const val BIT_NON_GRASS = 1
    private const val BIT_HAS_OVERLAYS = 2
    private const val BIT_LEGACY_BYTE_HEIGHT = 64
    private const val BIT_HAS_BIOME = 1 shl 20
    private const val BIT_NEW_BLOCK = 1 shl 21
    private const val BIT_NEW_BIOME = 1 shl 22
    private const val BIT_LEGACY_INT_BIOME = 1 shl 23
    private const val BIT_HAS_TOP_HEIGHT = 1 shl 24

    private const val OVERLAY_NON_WATER = 1
    private const val OVERLAY_NEW_BLOCK = 1 shl 10

    sealed interface MergeOutcome {
        /** 合并成功，至少从服务端补入了 [addedChunks] 个本地缺失区块。 */
        data class Merged(val zipBytes: ByteArray, val addedChunks: Int) : MergeOutcome

        /** 服务端能提供的区块本地都已经存在，无需改写本地文件。 */
        data object AlreadyComplete : MergeOutcome

        /** 本地或服务端不是受支持的 v7.8 / v8.8 Xaero 区域文件，保持本地原样。 */
        data object Unsupported : MergeOutcome
    }

    /**
     * 快速统计本地 `.zip` 里已有多少个非空区块（0..1024）。
     * 文件缺失、损坏、超限或格式版本不受支持时返回 null。
     */
    fun countChunks(localZip: Path): Int? {
        val raw = readRegionEntry(localZip) ?: return null
        val parsed = parseRegion(raw) ?: return null
        return parsed.chunkCount
    }

    /**
     * 将 [remoteZipBytes] 中本地缺失的区块合并进 [localZip]：
     * 本地已有区块 100% 保留，缺失区块按本地文件版本号适配方块 NBT 后填入并重编调色板。
     */
    fun mergeMissingChunks(localZip: Path, remoteZipBytes: ByteArray): MergeOutcome {
        val localRaw = readRegionEntry(localZip) ?: return MergeOutcome.Unsupported
        val remoteRaw = readRegionEntry(remoteZipBytes) ?: return MergeOutcome.Unsupported
        val local = parseRegion(localRaw) ?: return MergeOutcome.Unsupported
        val remote = parseRegion(remoteRaw) ?: return MergeOutcome.Unsupported

        var added = 0
        val mergedTiles = arrayOfNulls<TileData>(MAX_CHUNKS)
        for (i in 0 until MAX_CHUNKS) {
            val existing = local.tiles[i]
            if (existing != null) {
                mergedTiles[i] = existing
                continue
            }
            val incoming = remote.tiles[i] ?: continue
            mergedTiles[i] = adaptTileVersion(incoming, fromMajor = remote.major, toMajor = local.major)
            added++
        }
        if (added == 0) return MergeOutcome.AlreadyComplete
        val mergedRegion = ParsedRegion(local.major, local.minor, mergedTiles)
        return MergeOutcome.Merged(writeRegionZip(mergedRegion), added)
    }

    // ---- 内部数据模型 ----

    private class ParsedRegion(val major: Int, val minor: Int, val tiles: Array<TileData?>) {
        val chunkCount: Int get() = tiles.count { it != null }
    }

    private class TileData(
        val pixels: Array<PixelData>,
        val worldInterpretationVersion: Int,
        val writtenCaveStart: Int,
        val writtenCaveDepth: Int,
    )

    private class PixelData(
        val params: Int,
        val block: NbtCompound?,
        val topHeight: Int?,
        val overlays: List<OverlayData>,
        val biome: String?,
    )

    private class OverlayData(val params: Int, val block: NbtCompound?)

    private fun adaptTileVersion(tile: TileData, fromMajor: Int, toMajor: Int): TileData {
        if (fromMajor == toMajor) return tile
        val cache = HashMap<NbtCompound, NbtCompound>()
        fun adapt(nbt: NbtCompound): NbtCompound = cache.getOrPut(nbt) {
            if (fromMajor < 8 && toMajor >= 8) nbt.upgradeV7ToV8()
            else if (fromMajor >= 8 && toMajor < 8) nbt.downgradeV8ToV7()
            else nbt
        }
        val pixels = Array(tile.pixels.size) { i ->
            val p = tile.pixels[i]
            val newBlock = p.block?.let(::adapt)
            val newOverlays = if (p.overlays.isEmpty()) p.overlays else p.overlays.map { o ->
                OverlayData(o.params, o.block?.let(::adapt))
            }
            PixelData(p.params, newBlock, p.topHeight, newOverlays, p.biome)
        }
        return TileData(pixels, tile.worldInterpretationVersion, tile.writtenCaveStart, tile.writtenCaveDepth)
    }

    // ---- ZIP 读取与写出 ----

    private fun readRegionEntry(zipPath: Path): ByteArray? {
        if (!Files.isRegularFile(zipPath, NOFOLLOW_LINKS)) return null
        val size = try {
            Files.size(zipPath)
        } catch (_: IOException) {
            return null
        }
        if (size !in 1..XaeroRegionFiles.MAX_ZIP_BYTES) return null
        return try {
            ZipFile(zipPath.toFile()).use { zip ->
                val entry = zip.getEntry(XaeroRegionFiles.REGION_ENTRY)?.takeIf { !it.isDirectory } ?: return null
                if (entry.size > XaeroRegionFiles.MAX_ENTRY_BYTES) return null
                zip.getInputStream(entry).use(::readBounded)
            }
        } catch (_: ZipException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    private fun readRegionEntry(zipBytes: ByteArray): ByteArray? {
        if (zipBytes.isEmpty() || zipBytes.size > XaeroRegionFiles.MAX_ZIP_BYTES) return null
        return try {
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                var entries = 0
                while (true) {
                    val entry = zis.nextEntry ?: return null
                    if (++entries > XaeroRegionFiles.MAX_ENTRIES) return null
                    if (!entry.isDirectory && entry.name == XaeroRegionFiles.REGION_ENTRY) {
                        return readBounded(zis)
                    }
                }
            }
            null
        } catch (_: ZipException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    private fun readBounded(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > XaeroRegionFiles.MAX_ENTRY_BYTES) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    private fun writeRegionZip(region: ParsedRegion): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(BufferedOutputStream(bos)).use { zip ->
            zip.putNextEntry(ZipEntry(XaeroRegionFiles.REGION_ENTRY).apply { time = 0 })
            val out = DataOutputStream(BufferedOutputStream(zip))
            writeRegionPayload(out, region)
            out.flush()
            zip.closeEntry()
        }
        return bos.toByteArray()
    }

    // ---- region.xaero 二进制解析与编码 ----

    private fun parseRegion(bytes: ByteArray): ParsedRegion? = try {
        val input = DataInputStream(BufferedInputStream(ByteArrayInputStream(bytes)))
        if (input.read() != 0xFF) return null
        val version = input.readInt()
        val major = (version ushr 16) and 0xFFFF
        val minor = version and 0xFFFF
        if (major !in MIN_SUPPORTED_MAJOR..MAX_SUPPORTED_MAJOR || minor != SUPPORTED_MINOR) return null

        val blockPalette = ArrayList<NbtCompound>()
        val biomePalette = ArrayList<String>()
        val tiles = arrayOfNulls<TileData>(MAX_CHUNKS)

        while (true) {
            val coords = input.read()
            if (coords < 0) break
            val cx = (coords ushr 4) and 0x0F
            val cz = coords and 0x0F
            if (cx !in 0..7 || cz !in 0..7) return null
            for (tx in 0..3) {
                for (tz in 0..3) {
                    val firstInt = input.readInt()
                    if (firstInt == -1) continue
                    val pixels = Array(256) { i ->
                        val params = if (i == 0) firstInt else input.readInt()
                        readPixel(input, params, blockPalette, biomePalette) ?: return null
                    }
                    val worldInterp = input.readUnsignedByte()
                    val caveStart = input.readInt()
                    val caveDepth = input.readUnsignedByte()
                    tiles[(cx * 4 + tx) * 32 + (cz * 4 + tz)] = TileData(pixels, worldInterp, caveStart, caveDepth)
                }
            }
        }
        ParsedRegion(major, minor, tiles)
    } catch (_: EOFException) {
        null
    } catch (_: IOException) {
        null
    }

    private fun readPixel(
        input: DataInputStream,
        params: Int,
        blockPalette: MutableList<NbtCompound>,
        biomePalette: MutableList<String>,
    ): PixelData? {
        if ((params and BIT_LEGACY_BYTE_HEIGHT) != 0) return null
        val block = if ((params and BIT_NON_GRASS) != 0) {
            if ((params and BIT_NEW_BLOCK) != 0) {
                if (blockPalette.size >= MAX_PALETTE_SIZE) return null
                val nbt = NbtCodec.readNamedCompound(input) ?: return null
                blockPalette.add(nbt)
                nbt
            } else {
                val idx = input.readInt()
                if (idx !in blockPalette.indices) return null
                blockPalette[idx]
            }
        } else {
            null
        }
        val topHeight = if ((params and BIT_HAS_TOP_HEIGHT) != 0) input.readUnsignedByte() else null
        val overlays = if ((params and BIT_HAS_OVERLAYS) != 0) {
            val count = input.readUnsignedByte()
            if (count == 0) emptyList() else List(count) {
                val op = input.readInt()
                val oBlock = if ((op and OVERLAY_NON_WATER) != 0) {
                    if ((op and OVERLAY_NEW_BLOCK) != 0) {
                        if (blockPalette.size >= MAX_PALETTE_SIZE) return null
                        val nbt = NbtCodec.readNamedCompound(input) ?: return null
                        blockPalette.add(nbt)
                        nbt
                    } else {
                        val idx = input.readInt()
                        if (idx !in blockPalette.indices) return null
                        blockPalette[idx]
                    }
                } else {
                    null
                }
                OverlayData(op and OVERLAY_NEW_BLOCK.inv(), oBlock)
            }
        } else {
            emptyList()
        }
        val biome = if ((params and BIT_HAS_BIOME) != 0) {
            if ((params and BIT_NEW_BIOME) != 0) {
                if ((params and BIT_LEGACY_INT_BIOME) != 0) return null
                if (biomePalette.size >= MAX_PALETTE_SIZE) return null
                val name = input.readUTF()
                biomePalette.add(name)
                name
            } else {
                val idx = input.readInt()
                if (idx !in biomePalette.indices) return null
                biomePalette[idx]
            }
        } else {
            null
        }
        var cleanParams = params and (BIT_NEW_BLOCK or BIT_NEW_BIOME).inv()
        if (overlays.isEmpty()) cleanParams = cleanParams and BIT_HAS_OVERLAYS.inv()
        return PixelData(cleanParams, block, topHeight, overlays, biome)
    }

    private fun writeRegionPayload(out: DataOutputStream, region: ParsedRegion) {
        val blocks = LinkedHashMap<NbtCompound, Int>()
        val biomes = LinkedHashMap<String, Int>()
        out.writeByte(0xFF)
        out.writeInt((region.major shl 16) or region.minor)

        for (cx in 0..7) {
            for (cz in 0..7) {
                val any = (0..3).any { tx -> (0..3).any { tz -> region.tiles[(cx * 4 + tx) * 32 + (cz * 4 + tz)] != null } }
                if (!any) continue
                out.writeByte((cx shl 4) or cz)
                for (tx in 0..3) {
                    for (tz in 0..3) {
                        val tile = region.tiles[(cx * 4 + tx) * 32 + (cz * 4 + tz)]
                        if (tile == null) {
                            out.writeInt(-1)
                            continue
                        }
                        for (pixel in tile.pixels) writePixel(out, pixel, blocks, biomes)
                        out.writeByte(tile.worldInterpretationVersion)
                        out.writeInt(tile.writtenCaveStart)
                        out.writeByte(tile.writtenCaveDepth)
                    }
                }
            }
        }
    }

    private fun writePixel(
        out: DataOutputStream,
        pixel: PixelData,
        blocks: MutableMap<NbtCompound, Int>,
        biomes: MutableMap<String, Int>,
    ) {
        val newBlock = pixel.block != null && pixel.block !in blocks
        val newBiome = pixel.biome != null && pixel.biome !in biomes
        var params = pixel.params
        if (newBlock) params = params or BIT_NEW_BLOCK
        if (newBiome) params = params or BIT_NEW_BIOME
        out.writeInt(params)

        if (pixel.block != null) {
            if (newBlock) {
                blocks[pixel.block] = blocks.size
                NbtCodec.writeNamedCompound(out, pixel.block)
            } else {
                out.writeInt(blocks.getValue(pixel.block))
            }
        }
        if (pixel.topHeight != null) out.writeByte(pixel.topHeight)
        if (pixel.overlays.isNotEmpty()) {
            out.writeByte(pixel.overlays.size)
            for (overlay in pixel.overlays) {
                val newOverlay = overlay.block != null && overlay.block !in blocks
                var op = overlay.params
                if (newOverlay) op = op or OVERLAY_NEW_BLOCK
                out.writeInt(op)
                if (overlay.block != null) {
                    if (newOverlay) {
                        blocks[overlay.block] = blocks.size
                        NbtCodec.writeNamedCompound(out, overlay.block)
                    } else {
                        out.writeInt(blocks.getValue(overlay.block))
                    }
                }
            }
        }
        if (pixel.biome != null) {
            if (newBiome) {
                biomes[pixel.biome] = biomes.size
                out.writeUTF(pixel.biome)
            } else {
                out.writeInt(biomes.getValue(pixel.biome))
            }
        }
    }

    // ---- 最小无损 Java NBT 读写（仅用于方块状态调色板条目） ----

    private sealed interface NbtTag {
        val typeId: Int
    }

    private data class NbtByte(val v: Byte) : NbtTag { override val typeId = 1 }
    private data class NbtShort(val v: Short) : NbtTag { override val typeId = 2 }
    private data class NbtInt(val v: Int) : NbtTag { override val typeId = 3 }
    private data class NbtLong(val v: Long) : NbtTag { override val typeId = 4 }
    private data class NbtFloat(val bits: Int) : NbtTag { override val typeId = 5 }
    private data class NbtDouble(val bits: Long) : NbtTag { override val typeId = 6 }
    private class NbtByteArray(val v: ByteArray) : NbtTag {
        override val typeId = 7
        override fun equals(other: Any?) = other is NbtByteArray && v.contentEquals(other.v)
        override fun hashCode() = v.contentHashCode()
    }
    private data class NbtString(val v: String) : NbtTag { override val typeId = 8 }
    private data class NbtList(val elementType: Int, val items: List<NbtTag>) : NbtTag { override val typeId = 9 }
    private data class NbtCompound(val entries: Map<String, NbtTag>) : NbtTag {
        override val typeId = 10

        /** 复刻 Xaero `OldFormatSupport.fixBlockState262_263`：将 v7 `Name`/`Properties` 升为 v8 `id`/`properties`。 */
        fun upgradeV7ToV8(): NbtCompound {
            if ("Name" !in entries && "Properties" !in entries) return this
            val out = LinkedHashMap<String, NbtTag>(entries.size)
            for ((k, v) in entries) {
                when {
                    k == "Name" && v is NbtString && "id" !in entries -> out["id"] = v
                    k == "Properties" && v is NbtCompound && "properties" !in entries -> out["properties"] = v
                    else -> out[k] = v
                }
            }
            return NbtCompound(out)
        }

        fun downgradeV8ToV7(): NbtCompound {
            if ("id" !in entries && "properties" !in entries) return this
            val out = LinkedHashMap<String, NbtTag>(entries.size)
            for ((k, v) in entries) {
                when {
                    k == "id" && v is NbtString && "Name" !in entries -> out["Name"] = v
                    k == "properties" && v is NbtCompound && "Properties" !in entries -> out["Properties"] = v
                    else -> out[k] = v
                }
            }
            return NbtCompound(out)
        }
    }
    private class NbtIntArray(val v: IntArray) : NbtTag {
        override val typeId = 11
        override fun equals(other: Any?) = other is NbtIntArray && v.contentEquals(other.v)
        override fun hashCode() = v.contentHashCode()
    }
    private class NbtLongArray(val v: LongArray) : NbtTag {
        override val typeId = 12
        override fun equals(other: Any?) = other is NbtLongArray && v.contentEquals(other.v)
        override fun hashCode() = v.contentHashCode()
    }

    private object NbtCodec {
        fun readNamedCompound(input: DataInputStream): NbtCompound? {
            if (input.read() != 10) return null
            input.readUTF() // root name（通常为空字符串）
            return readCompound(input, 0)
        }

        private fun readCompound(input: DataInputStream, depth: Int): NbtCompound? {
            if (depth > MAX_NBT_DEPTH) return null
            val map = LinkedHashMap<String, NbtTag>()
            while (true) {
                val type = input.read()
                if (type < 0) return null
                if (type == 0) return NbtCompound(map)
                if (map.size >= MAX_NBT_ENTRIES) return null
                val name = input.readUTF()
                val tag = readPayload(input, type, depth + 1) ?: return null
                map[name] = tag
            }
        }

        private fun readPayload(input: DataInputStream, type: Int, depth: Int): NbtTag? {
            if (depth > MAX_NBT_DEPTH) return null
            return when (type) {
                1 -> NbtByte(input.readByte())
                2 -> NbtShort(input.readShort())
                3 -> NbtInt(input.readInt())
                4 -> NbtLong(input.readLong())
                5 -> NbtFloat(input.readInt())
                6 -> NbtDouble(input.readLong())
                7 -> {
                    val n = input.readInt()
                    if (n !in 0..MAX_NBT_ENTRIES) return null
                    NbtByteArray(ByteArray(n).also(input::readFully))
                }
                8 -> NbtString(input.readUTF())
                9 -> {
                    val elemType = input.read()
                    val n = input.readInt()
                    if (elemType < 0 || n !in 0..MAX_NBT_ENTRIES) return null
                    if (elemType == 0 && n > 0) return null
                    val list = ArrayList<NbtTag>(n)
                    repeat(n) { list.add(readPayload(input, elemType, depth + 1) ?: return null) }
                    NbtList(elemType, list)
                }
                10 -> readCompound(input, depth)
                11 -> {
                    val n = input.readInt()
                    if (n !in 0..MAX_NBT_ENTRIES) return null
                    NbtIntArray(IntArray(n) { input.readInt() })
                }
                12 -> {
                    val n = input.readInt()
                    if (n !in 0..MAX_NBT_ENTRIES) return null
                    NbtLongArray(LongArray(n) { input.readLong() })
                }
                else -> null
            }
        }

        fun writeNamedCompound(out: DataOutputStream, compound: NbtCompound) {
            out.writeByte(10)
            out.writeUTF("")
            writeCompound(out, compound)
        }

        private fun writeCompound(out: DataOutputStream, compound: NbtCompound) {
            for ((k, v) in compound.entries) {
                out.writeByte(v.typeId)
                out.writeUTF(k)
                writePayload(out, v)
            }
            out.writeByte(0)
        }

        private fun writePayload(out: DataOutputStream, tag: NbtTag) {
            when (tag) {
                is NbtByte -> out.writeByte(tag.v.toInt())
                is NbtShort -> out.writeShort(tag.v.toInt())
                is NbtInt -> out.writeInt(tag.v)
                is NbtLong -> out.writeLong(tag.v)
                is NbtFloat -> out.writeInt(tag.bits)
                is NbtDouble -> out.writeLong(tag.bits)
                is NbtByteArray -> { out.writeInt(tag.v.size); out.write(tag.v) }
                is NbtString -> out.writeUTF(tag.v)
                is NbtList -> {
                    out.writeByte(tag.elementType)
                    out.writeInt(tag.items.size)
                    for (item in tag.items) writePayload(out, item)
                }
                is NbtCompound -> writeCompound(out, tag)
                is NbtIntArray -> { out.writeInt(tag.v.size); for (x in tag.v) out.writeInt(x) }
                is NbtLongArray -> { out.writeInt(tag.v.size); for (x in tag.v) out.writeLong(x) }
            }
        }
    }
}
