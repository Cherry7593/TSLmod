package cn.zenoxs.tslmod.xaero

import cn.zenoxs.tslmod.xaero.XaeroJson.int
import cn.zenoxs.tslmod.xaero.XaeroJson.long
import cn.zenoxs.tslmod.xaero.XaeroJson.string
import com.google.gson.JsonObject

/** 服务端区域版本：[t] 为源 `.mca` 秒级 mtime，[s] 为 `.zip` 字节数。 */
data class RemoteRegion(val t: Long, val s: Long) {
    val mtimeMs get() = t * 1000L
}

/** `<baseUrl>/<dim>/buckets/<bx>_<bz>.json` 的解析结果。 */
data class XaeroBucketIndex(val dim: String, val bucket: RegionPos, val regions: Map<RegionPos, RemoteRegion>) {
    companion object {
        const val MAX_BYTES = 512 * 1024
        /** 秒级时间戳上限（约 9999 年），避免乘 1000 溢出。 */
        private const val MAX_T = 253_402_300_799L

        /**
         * 严格解析桶索引：维度与桶坐标必须与请求一致，区域必须真的落在本桶内，大小不超过单区上限。
         * 根对象与区域条目允许出现未来新增字段（静态站由我们自己的工具生成，留扩展余地）。
         */
        fun parse(bytes: ByteArray, expectedDim: String, expectedBucket: RegionPos): XaeroBucketIndex? {
            val root = XaeroJson.parseObject(bytes, MAX_BYTES, 4) ?: return null
            if (root.long("v") != 1L || root.string("dim") != expectedDim) return null
            if (root.int("bx") != expectedBucket.x || root.int("bz") != expectedBucket.z) return null
            val regions = root["regions"] as? JsonObject ?: return null
            val out = LinkedHashMap<RegionPos, RemoteRegion>()
            for ((key, value) in regions.entrySet()) {
                val pos = XaeroRegionMath.parseKey(key) ?: return null
                if (XaeroRegionMath.bucketOf(pos) != expectedBucket) return null
                val entry = value as? JsonObject ?: return null
                val t = entry.long("t")?.takeIf { it in 1..MAX_T } ?: return null
                val s = entry.long("s")?.takeIf { it in 1..XaeroRegionFiles.MAX_ZIP_BYTES } ?: return null
                out[pos] = RemoteRegion(t, s)
            }
            return XaeroBucketIndex(expectedDim, expectedBucket, out)
        }
    }
}

/** 桶索引的内存缓存；404 按空桶短期缓存。时钟由调用方注入，便于测试。 */
class XaeroBucketCache(
    private val ttlMs: Long = 5 * 60_000L,
    private val missingTtlMs: Long = 60_000L,
) {
    data class Key(val dim: String, val bucket: RegionPos)

    sealed interface Entry {
        data class Present(val index: XaeroBucketIndex) : Entry
        data object Missing : Entry
    }

    private data class Slot(val entry: Entry, val expiresAt: Long)
    private val slots = HashMap<Key, Slot>()

    @Synchronized
    fun get(key: Key, now: Long): Entry? {
        val slot = slots[key] ?: return null
        if (now >= slot.expiresAt) { slots.remove(key); return null }
        return slot.entry
    }

    @Synchronized
    fun putPresent(key: Key, index: XaeroBucketIndex, now: Long) { sweep(now); slots[key] = Slot(Entry.Present(index), now + ttlMs) }

    @Synchronized
    fun putMissing(key: Key, now: Long) { sweep(now); slots[key] = Slot(Entry.Missing, now + missingTtlMs) }

    /** 一路跑图时清掉已过期的桶，避免缓存只增不减。 */
    private fun sweep(now: Long) {
        if (slots.size >= SWEEP_THRESHOLD) slots.values.removeIf { now >= it.expiresAt }
    }

    private companion object { const val SWEEP_THRESHOLD = 64 }

    @Synchronized
    fun invalidate(key: Key) { slots.remove(key) }

    @Synchronized
    fun clear() = slots.clear()

    @get:Synchronized
    val size get() = slots.size
}

/** 失败指数退避：第 n 次连续失败后等待 `min(base·2^(n-1), max)`，成功后清零。 */
class XaeroBackoff(private val baseMs: Long = 5_000L, private val maxMs: Long = 10 * 60_000L) {
    private data class State(val failures: Int, val retryAt: Long)
    private val states = HashMap<String, State>()

    @Synchronized
    fun allowed(key: String, now: Long): Boolean = states[key]?.let { now >= it.retryAt } ?: true

    /** 若当前仍在退避窗口内，返回到期时间戳；已可重试返回 null。 */
    @Synchronized
    fun retryAt(key: String, now: Long): Long? = states[key]?.retryAt?.takeIf { now < it }

    @Synchronized
    fun failure(key: String, now: Long): Long {
        // 早已过了重试时间且又过了一个最大周期的旧条目没有保留价值，顺手清掉以防无限增长。
        if (states.size >= 256) states.values.removeIf { now >= it.retryAt + maxMs }
        val failures = (states[key]?.failures ?: 0) + 1
        val shift = (failures - 1).coerceAtMost(20)
        val delay = (baseMs shl shift).coerceIn(baseMs, maxMs)
        states[key] = State(failures, now + delay)
        return delay
    }

    @Synchronized
    fun success(key: String) { states.remove(key) }

    @Synchronized
    fun clear() = states.clear()
}
