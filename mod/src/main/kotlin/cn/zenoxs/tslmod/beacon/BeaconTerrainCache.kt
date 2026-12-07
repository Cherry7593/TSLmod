package cn.zenoxs.tslmod.beacon

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.CRC32

/**
 * 客户端本地轻量地形缓存：每个区块 8×8 个 ARGB 采样（256 字节），按“服务器 + 维度”分文件。
 *
 * - 内存与磁盘共用 LRU，上限 [capacity] 个区块（默认 4096 ≈ 1 MB）；
 * - 文件格式：魔数 `TSLT`、版本、条目数、条目（区块 X/Z + 64 个 Int，按最久未用到最近使用排序）、CRC32；
 * - 任何损坏（魔数/版本/长度/校验不符）都返回 null，由调用方重建，不抛到游戏里。
 *
 * 非线程安全：只在客户端主线程读写；落盘时先 [encode] 成字节，再交给后台线程 [writeAtomic]。
 */
class BeaconTerrainCache(val capacity: Int = DEFAULT_CAPACITY) {
    /** 不改变次序的只读索引；与 [entries] 始终同步。 */
    private val index = HashMap<Long, IntArray>()
    private val entries = object : LinkedHashMap<Long, IntArray>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, IntArray>?): Boolean {
            val evict = size > capacity
            if (evict && eldest != null) index.remove(eldest.key)
            return evict
        }
    }

    /** 自上次 [encode] 以来是否有新写入。 */
    var dirty = false
        private set
    /** 每次写入递增；界面据此判断是否需要重画底图。 */
    var revision = 0L
        private set

    val size get() = entries.size

    /** 读取并刷新 LRU 次序。 */
    fun get(cx: Int, cz: Int): IntArray? = entries[key(cx, cz)]

    /** 只读查看，不改变 LRU 次序（每帧绘制用）。 */
    fun peek(cx: Int, cz: Int): IntArray? = index[key(cx, cz)]

    fun contains(cx: Int, cz: Int) = index.containsKey(key(cx, cz))

    fun put(cx: Int, cz: Int, pixels: IntArray) {
        require(pixels.size == PIXELS)
        val k = key(cx, cz)
        val old = entries[k]
        if (old != null && old.contentEquals(pixels)) return
        val copy = pixels.copyOf()
        index[k] = copy
        entries[k] = copy
        dirty = true
        revision++
    }

    /** LRU 次序（最久未用在前），测试与序列化使用。 */
    fun keysOldestFirst(): List<Pair<Int, Int>> = entries.keys.map { Pair((it shr 32).toInt(), it.toInt()) }

    fun encode(): ByteArray {
        val out = ByteArrayOutputStream(16 + entries.size * ENTRY_BYTES)
        DataOutputStream(out).use { data ->
            data.writeInt(MAGIC)
            data.writeInt(VERSION)
            data.writeInt(entries.size)
            for ((k, pixels) in entries) {
                data.writeInt((k shr 32).toInt())
                data.writeInt(k.toInt())
                for (p in pixels) data.writeInt(p)
            }
        }
        val body = out.toByteArray()
        val crc = CRC32().apply { update(body) }.value
        dirty = false
        return body + ByteArray(8).also { buf -> for (i in 0 until 8) buf[i] = (crc shr (56 - 8 * i)).toByte() }
    }

    companion object {
        const val DEFAULT_CAPACITY = 4096
        const val SAMPLES = 8
        const val PIXELS = SAMPLES * SAMPLES
        const val MAGIC = 0x54534C54 // "TSLT"
        const val VERSION = 1
        private const val ENTRY_BYTES = 8 + PIXELS * 4

        fun key(cx: Int, cz: Int) = (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)

        /** 解析失败（任何损坏）返回 null。超过容量的旧条目按 LRU 自然淘汰。 */
        fun decode(bytes: ByteArray, capacity: Int = DEFAULT_CAPACITY): BeaconTerrainCache? {
            if (bytes.size < 12 + 8) return null
            val body = bytes.copyOfRange(0, bytes.size - 8)
            var stored = 0L
            for (i in bytes.size - 8 until bytes.size) stored = (stored shl 8) or (bytes[i].toLong() and 0xFF)
            if (CRC32().apply { update(body) }.value != stored) return null
            return try {
                DataInputStream(ByteArrayInputStream(body)).use { data ->
                    if (data.readInt() != MAGIC || data.readInt() != VERSION) return null
                    val count = data.readInt()
                    if (count < 0 || body.size.toLong() != 12L + count.toLong() * ENTRY_BYTES) return null
                    val cache = BeaconTerrainCache(capacity)
                    repeat(count) {
                        val cx = data.readInt(); val cz = data.readInt()
                        cache.put(cx, cz, IntArray(PIXELS) { data.readInt() })
                    }
                    cache.dirty = false
                    cache
                }
            } catch (_: EOFException) { null } catch (_: IOException) { null }
        }

        /** 读取缓存文件；不存在、读失败或损坏都返回一个空缓存。 */
        fun load(path: Path, capacity: Int = DEFAULT_CAPACITY): BeaconTerrainCache = try {
            if (Files.isRegularFile(path)) decode(Files.readAllBytes(path), capacity) ?: BeaconTerrainCache(capacity)
            else BeaconTerrainCache(capacity)
        } catch (_: IOException) { BeaconTerrainCache(capacity) } catch (_: SecurityException) { BeaconTerrainCache(capacity) }

        /** 原子写盘：先写 `.tmp` 再改名替换；失败时清理临时文件并抛出 [IOException]。 */
        fun writeAtomic(path: Path, bytes: ByteArray) {
            path.parent?.let(Files::createDirectories)
            val tmp = path.resolveSibling(path.fileName.toString() + ".tmp")
            try {
                Files.write(tmp, bytes)
                try {
                    Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                Files.deleteIfExists(tmp)
            }
        }

        /** `<serverHash>_<dimHash>.bin`：两段各取 SHA-256 前 16 位十六进制，不把服务器地址明文写进文件名。 */
        fun fileName(server: String, dimension: String) = "${hash(server.trim().lowercase())}_${hash(dimension)}.bin"

        private fun hash(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.encodeToByteArray())
            .take(8).joinToString("") { "%02x".format(it) }
    }
}

/** 地图色明暗（与原版地图的 LOW / NORMAL / HIGH 三档一致：180 / 220 / 255）。 */
object BeaconTerrainColor {
    const val LOW = 0
    const val NORMAL = 1
    const val HIGH = 2
    private val factor = intArrayOf(180, 220, 255)

    /** 当前采样比北侧高 → 迎光（HIGH）；相同 → NORMAL；更低 → 背光（LOW）。 */
    fun slope(height: Int, northHeight: Int) = when {
        height > northHeight -> HIGH
        height < northHeight -> LOW
        else -> NORMAL
    }

    /** 水体按深度着色：浅水更亮、深水更暗，带棋盘抖动让过渡柔和。 */
    fun waterDepth(depth: Int, x: Int, z: Int): Int {
        val d = depth * 0.1 + ((x + z) and 1) * 0.2
        return when { d < 0.5 -> HIGH; d > 0.9 -> LOW; else -> NORMAL }
    }

    /** 将 0xRRGGBB 底色按档位调暗，输出不透明 ARGB。 */
    fun shade(rgb: Int, level: Int): Int {
        val f = factor[level.coerceIn(LOW, HIGH)]
        val r = (rgb shr 16 and 0xFF) * f / 255
        val g = (rgb shr 8 and 0xFF) * f / 255
        val b = (rgb and 0xFF) * f / 255
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
