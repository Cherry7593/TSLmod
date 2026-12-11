package cn.zenoxs.tslmod.xaero

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** 一轮同步的不可变上下文；[generation] 过期后，属于它的任何结果都会被丢弃。 */
data class XaeroSyncContext(
    val generation: Int,
    val serverId: String,
    val baseUrl: String,
    /** 静态站维度目录名（已校验）。 */
    val dim: String,
    /** 当前 Xaero 多人世界地表缓存目录。 */
    val folder: Path,
    val mode: MergeMode,
    val overwriteOlderLocal: Boolean,
)

/** 已下载并校验通过、等待在主线程提交的区域；[temp] 在提交或丢弃前由它独占。 */
class PreparedRegion(
    val context: XaeroSyncContext,
    val pos: RegionPos,
    val temp: Path,
    val remote: RemoteRegion,
    /** 下载前看到的本地状态；null 表示当时缺失，提交时只做“不覆盖”发布。 */
    val expectedLocal: LocalRegion?,
    /** 落盘后设置的文件修改时间：整文件同步用服务端时间，区块级合并保留本地与服务端较大者。 */
    val commitMtimeMs: Long = remote.mtimeMs,
)

fun interface XaeroSyncHost {
    /** 在工作线程回调；实现方必须最终调用 [XaeroSyncEngine.commit] 或 [XaeroSyncEngine.discard]。 */
    fun onPrepared(prepared: PreparedRegion)
}

/**
 * 小地图同步调度核心（纯 JDK，不依赖 Minecraft / Xaero）：
 * 按优先级把区域任务投给后台线程池，拉取桶索引（带 TTL 缓存与退避），按合并策略决定是否下载，
 * 下载后写临时文件并校验，再交给宿主在主线程提交。代际号用于断线/切服/切维度时一刀切取消；
 * 会话级缓存在 [reset] 时整体换新，迟到的旧响应只能写进已被丢弃的旧对象。
 */
class XaeroSyncEngine(
    private val fetcher: XaeroFetcher,
    private val executor: ExecutorService,
    private val host: XaeroSyncHost,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class SessionState {
        val buckets = XaeroBucketCache()
        val backoff = XaeroBackoff()
        /** 固定分段锁：同一桶串行拉取，不随跑图范围增长。 */
        val bucketLocks = Array(32) { Any() }
        val completed = ConcurrentHashMap<String, AtomicInteger>()
        val metadata = ConcurrentHashMap<Path, XaeroSyncMetadata>()
        /** 某区域因桶/单区网络退避被跳过时记下最早可补拉时间，待退避到期后由主循环自动补齐（防止中心挖空）。 */
        @Volatile var retryAfterMs: Long = Long.MAX_VALUE
    }

    private val generation = AtomicInteger()
    @Volatile private var state = SessionState()
    /** 区域键 → 所属代际；同代内去重，跨代不会误删新任务的占位。 */
    private val pending = ConcurrentHashMap<String, Int>()
    /** 排队任务的认领令牌：工作线程开始执行或规划器撤回时原子地抢占，二者只会有一个成功。 */
    private class Task(val generation: Int) {
        val claimed = AtomicBoolean()
        @Volatile var future: Future<*>? = null
    }
    private val tasks = ConcurrentHashMap<String, Task>()
    /** 正被某次准备独占的临时文件；跨代际共享，防止新旧任务互删同名临时文件。 */
    private val tempOwners = ConcurrentHashMap.newKeySet<Path>()

    val currentGeneration get() = generation.get()
    val queued get() = pending.size

    /** 若本轮有区域因瞬时网络失败/退避被跳过且退避已到期，返回 true 并消费该标记，提醒宿主重新规划补齐。 */
    fun consumeDueRetry(): Boolean {
        val session = state
        val due = session.retryAfterMs
        if (due == Long.MAX_VALUE || clock() < due) return false
        session.retryAfterMs = Long.MAX_VALUE
        return true
    }

    private fun scheduleRetryAt(session: SessionState, retryAtMs: Long) {
        val current = session.retryAfterMs
        if (retryAtMs < current) session.retryAfterMs = retryAtMs
    }

    fun completed(serverId: String, dim: String) = state.completed["$serverId/$dim"]?.get() ?: 0

    /** 取消进行中的任务并开启新代际；保留桶缓存与统计（用于切维度、重新规划）。 */
    fun cancel(): Int {
        val next = generation.incrementAndGet()
        tasks.values.forEach { it.claimed.set(true); it.future?.cancel(true) }
        tasks.clear()
        pending.clear()
        (executor as? ThreadPoolExecutor)?.purge()
        return next
    }

    /** 断线、切服或收到新配置：取消一切并换上全新的缓存、退避与统计。 */
    fun reset(): Int {
        state = SessionState()
        return cancel()
    }

    /**
     * 以 [center] 为圆心规划一轮；返回新排队的区域数。过期上下文直接忽略。
     * 不在新窗口内、尚未开始的旧排队任务会被撤掉，避免一路跑图时队列无限堆积。
     */
    fun plan(context: XaeroSyncContext, center: RegionPos, radius: Int): Int {
        if (stale(context)) return 0
        val window = XaeroRegionMath.plan(center, radius)
        val keys = window.mapTo(HashSet()) { pendingKey(context, it) }
        for ((key, task) in tasks) {
            if (task.future?.isDone == true) tasks.remove(key, task)
            else if (key !in keys && task.claimed.compareAndSet(false, true)) {
                // 只撤回尚未开始的任务；正在执行的任务自己会释放占位。
                task.future?.cancel(false)
                tasks.remove(key, task)
                pending.remove(key, task.generation)
            }
        }
        (executor as? ThreadPoolExecutor)?.purge()
        val session = state
        var scheduled = 0
        for (pos in window) {
            val key = pendingKey(context, pos)
            if (pending.putIfAbsent(key, context.generation) != null) continue
            val task = Task(context.generation)
            try {
                tasks[key] = task
                task.future = executor.submit { if (task.claimed.compareAndSet(false, true)) runRegion(session, context, pos, key) }
                scheduled++
            } catch (_: RejectedExecutionException) {
                tasks.remove(key, task)
                pending.remove(key, context.generation)
                break
            }
        }
        return scheduled
    }

    private fun runRegion(session: SessionState, context: XaeroSyncContext, pos: RegionPos, key: String) {
        var handedOff = false
        try {
            if (stale(context)) return
            val prepared = prepare(session, context, pos) ?: return
            if (stale(context)) { release(prepared); return }
            try {
                host.onPrepared(prepared)
                handedOff = true
            } catch (e: RuntimeException) {
                release(prepared) // 移交失败：回收临时文件与占位，不泄漏
                throw e
            }
        } catch (_: IOException) {
            if (!stale(context)) {
                val now = clock()
                val delay = session.backoff.failure(regionKey(context, pos), now)
                scheduleRetryAt(session, now + delay)
            }
        } finally {
            if (!handedOff) pending.remove(key, context.generation)
        }
    }

    private fun prepare(session: SessionState, context: XaeroSyncContext, pos: RegionPos): PreparedRegion? {
        val regionKey = regionKey(context, pos)
        val now = clock()
        val regionRetryAt = session.backoff.retryAt(regionKey, now)
        if (regionRetryAt != null) {
            scheduleRetryAt(session, regionRetryAt)
            return null
        }
        val bucket = XaeroRegionMath.bucketOf(pos)
        val index = bucket(session, context, bucket) ?: return null
        val remote = index.regions[pos] ?: return null
        if (XaeroRegionFiles.targetBlocked(context.folder, pos)) return null
        val local = XaeroRegionFiles.localState(context.folder, pos)
        val decision = decide(session, context, pos, remote, local)
        if (!decision.download) return null
        val localPath = context.folder.resolve(XaeroRegionFiles.fileName(pos))
        if (decision.mergeMissing) {
            val existingChunks = XaeroRegionMerger.countChunks(localPath) ?: return null
            if (existingChunks >= XaeroRegionMerger.MAX_CHUNKS) {
                if (local != null) recordMerged(session, context, pos, remote.t, local)
                return null
            }
        }
        if (stale(context)) return null
        val result = fetcher.get(XaeroSyncCodec.regionUrl(context.baseUrl, context.dim, pos), XaeroRegionFiles.MAX_ZIP_BYTES)
        if (stale(context)) return null
        return when (result) {
            is FetchResult.Ok -> {
                if (result.bytes.size.toLong() != remote.s) {
                    // 桶索引与文件不一致（站点正在更新）：丢弃旧索引并退避。
                    session.buckets.invalidate(XaeroBucketCache.Key(context.dim, bucket))
                    session.backoff.failure(regionKey, clock())
                    return null
                }
                val payloadBytes: ByteArray
                val commitMtimeMs: Long
                if (decision.mergeMissing) {
                    when (val merged = XaeroRegionMerger.mergeMissingChunks(localPath, result.bytes)) {
                        is XaeroRegionMerger.MergeOutcome.Merged -> {
                            payloadBytes = merged.zipBytes
                            commitMtimeMs = maxOf(local?.mtimeMs ?: 0L, remote.mtimeMs)
                        }
                        XaeroRegionMerger.MergeOutcome.AlreadyComplete -> {
                            if (local != null) recordMerged(session, context, pos, remote.t, local)
                            session.backoff.success(regionKey)
                            return null
                        }
                        XaeroRegionMerger.MergeOutcome.Unsupported -> return null
                    }
                } else {
                    payloadBytes = result.bytes
                    commitMtimeMs = remote.mtimeMs
                }
                val tempPath = context.folder.resolve(XaeroRegionFiles.tempName(pos))
                if (!tempOwners.add(tempPath)) return null // 旧代际任务仍持有该临时文件，下一轮再试。
                val temp = try {
                    XaeroRegionFiles.writeTemp(context.folder, pos, payloadBytes)
                } catch (e: IOException) {
                    tempOwners.remove(tempPath)
                    throw e
                }
                if (temp == null) {
                    tempOwners.remove(tempPath)
                    session.backoff.failure(regionKey, clock())
                    return null
                }
                session.backoff.success(regionKey)
                PreparedRegion(context, pos, temp, remote, local, commitMtimeMs)
            }
            FetchResult.NotFound -> {
                session.buckets.invalidate(XaeroBucketCache.Key(context.dim, bucket))
                session.backoff.failure(regionKey, clock())
                null
            }
            is FetchResult.Failed -> {
                val failNow = clock()
                val delay = session.backoff.failure(regionKey, failNow)
                scheduleRetryAt(session, failNow + delay)
                null
            }
        }
    }

    private fun bucket(session: SessionState, context: XaeroSyncContext, bucket: RegionPos): XaeroBucketIndex? {
        val key = XaeroBucketCache.Key(context.dim, bucket)
        val lock = session.bucketLocks[Math.floorMod(key.hashCode(), session.bucketLocks.size)]
        synchronized(lock) {
            when (val cached = session.buckets.get(key, clock())) {
                is XaeroBucketCache.Entry.Present -> return cached.index
                XaeroBucketCache.Entry.Missing -> return null
                null -> {}
            }
            val backoffKey = "bucket:${context.dim}/${bucket.key}"
            val now = clock()
            val bucketRetryAt = session.backoff.retryAt(backoffKey, now)
            if (bucketRetryAt != null) {
                scheduleRetryAt(session, bucketRetryAt)
                return null
            }
            if (stale(context)) return null
            val result = fetcher.get(XaeroSyncCodec.bucketUrl(context.baseUrl, context.dim, bucket), XaeroBucketIndex.MAX_BYTES.toLong())
            if (stale(context)) return null // 迟到的响应不进缓存
            return when (result) {
                is FetchResult.Ok -> {
                    val index = XaeroBucketIndex.parse(result.bytes, context.dim, bucket)
                    if (index == null) {
                        val failNow = clock()
                        scheduleRetryAt(session, failNow + session.backoff.failure(backoffKey, failNow))
                    } else {
                        session.backoff.success(backoffKey)
                        session.buckets.putPresent(key, index, clock())
                    }
                    index
                }
                FetchResult.NotFound -> { session.backoff.success(backoffKey); session.buckets.putMissing(key, clock()); null }
                is FetchResult.Failed -> {
                    val failNow = clock()
                    scheduleRetryAt(session, failNow + session.backoff.failure(backoffKey, failNow))
                    null
                }
            }
        }
    }

    private fun decide(session: SessionState, context: XaeroSyncContext, pos: RegionPos, remote: RemoteRegion, local: LocalRegion?): MergeDecision {
        val record = metadataFor(session, context.folder).get(context.serverId, context.dim, pos)
        return XaeroMergePolicy.decide(context.mode, context.overwriteOlderLocal, local, record, remote)
    }

    /**
     * 在主线程调用：重新确认代际与合并决策（玩家可能刚刚存过盘），再提交并记录元数据。
     * 原本缺失的区域用“不覆盖”方式发布：期间若 Xaero 抢先写出了文件，保留玩家的那份。
     * 返回 true 表示已写入目标文件，调用方应通知 Xaero 刷新。
     */
    fun commit(prepared: PreparedRegion): Boolean {
        val context = prepared.context
        val session = state
        try {
            if (stale(context)) return false
            val local = XaeroRegionFiles.localState(context.folder, prepared.pos)
            if (local != prepared.expectedLocal || !decide(session, context, prepared.pos, prepared.remote, local).download) return false
            val written = if (local == null) {
                XaeroRegionFiles.publishNew(prepared.temp, context.folder, prepared.pos, prepared.commitMtimeMs) ?: return false
            } else {
                XaeroRegionFiles.commit(prepared.temp, context.folder, prepared.pos, prepared.commitMtimeMs)
            }
            val meta = metadataFor(session, context.folder)
            meta.put(context.serverId, context.dim, prepared.pos, SyncedRecord(prepared.remote.t, written.mtimeMs, written.size))
            try { meta.save(context.folder) } catch (_: IOException) {} // 元数据只影响后续判断，写不进去也不回滚区域。
            session.completed.computeIfAbsent("${context.serverId}/${context.dim}") { AtomicInteger() }.incrementAndGet()
            return true
        } catch (_: IOException) {
            if (!stale(context)) session.backoff.failure(regionKey(context, prepared.pos), clock())
            return false
        } finally {
            release(prepared)
            pending.remove(pendingKey(context, prepared.pos), context.generation)
        }
    }

    /** 宿主决定暂不提交（例如 Xaero 正在存盘该区域）：删除临时文件，下一轮再试。 */
    fun discard(prepared: PreparedRegion) {
        release(prepared)
        pending.remove(pendingKey(prepared.context, prepared.pos), prepared.context.generation)
    }

    private fun release(prepared: PreparedRegion) {
        try { Files.deleteIfExists(prepared.temp) } catch (_: IOException) {}
        tempOwners.remove(prepared.temp)
    }

    private fun recordMerged(session: SessionState, context: XaeroSyncContext, pos: RegionPos, remoteT: Long, local: LocalRegion) {
        val meta = metadataFor(session, context.folder)
        meta.put(context.serverId, context.dim, pos, SyncedRecord(remoteT, local.mtimeMs, local.size))
        try { meta.save(context.folder) } catch (_: IOException) {}
    }

    private fun metadataFor(session: SessionState, folder: Path) = session.metadata.computeIfAbsent(folder) { XaeroSyncMetadata.load(it) }
    private fun stale(context: XaeroSyncContext) = context.generation != generation.get()
    private fun pendingKey(context: XaeroSyncContext, pos: RegionPos) = "${context.dim}/${pos.key}"
    private fun regionKey(context: XaeroSyncContext, pos: RegionPos) = "${context.serverId}/${context.dim}/${pos.key}"
}
