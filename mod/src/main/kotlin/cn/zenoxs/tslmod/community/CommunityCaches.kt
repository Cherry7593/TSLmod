package cn.zenoxs.tslmod.community

import java.util.ArrayDeque
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future

/**
 * 按「代价」（像素数）与条数双重封顶的 LRU 记账。只记账不持有资源：[put] / [shrink] 返回被淘汰的键，
 * 由调用方释放对应纹理。只在主线程上使用。
 */
class LruBudget<K>(private val maxCost: Long, private val maxEntries: Int) {
    private val entries = LinkedHashMap<K, Long>(16, 0.75f, true)
    var totalCost = 0L
        private set
    val size get() = entries.size

    operator fun contains(key: K) = key in entries

    /** 标记最近使用。 */
    fun touch(key: K) {
        entries[key]
    }

    fun put(key: K, cost: Long): List<K> {
        entries.remove(key)?.let { totalCost -= it }
        entries[key] = cost
        totalCost += cost
        return shrink(keep = key)
    }

    fun remove(key: K): Boolean {
        val cost = entries.remove(key) ?: return false
        totalCost -= cost
        return true
    }

    fun clear(): List<K> = entries.keys.toList().also { entries.clear(); totalCost = 0 }

    private fun shrink(keep: K): List<K> {
        val evicted = ArrayList<K>()
        val it = entries.entries.iterator()
        while ((totalCost > maxCost || entries.size > maxEntries) && it.hasNext()) {
            val (key, cost) = it.next()
            if (key == keep) continue
            it.remove()
            totalCost -= cost
            evicted += key
        }
        return evicted
    }
}

/**
 * 并发上限 + 后进先出的任务闸门：滚动列表时最新进入视野的图片先下载。
 * 任务是返回 [CompletableFuture] 的工厂；完成（无论成败）后放行下一个。线程安全。
 */
class LifoGate(private val maxConcurrent: Int) {
    private val queue = ArrayDeque<Pending>()
    private var running = 0

    private inner class Pending(val start: () -> CompletableFuture<*>, var cancelled: Boolean = false)

    /** 提交任务；返回的句柄可以取消尚未开始的任务。 */
    fun submit(start: () -> CompletableFuture<*>): () -> Unit {
        val pending = Pending(start)
        synchronized(this) { queue.addLast(pending) }
        pump()
        return { synchronized(this) { pending.cancelled = true; queue.remove(pending) } }
    }

    val active get() = synchronized(this) { running }
    val queued get() = synchronized(this) { queue.size }

    private fun pump() {
        while (true) {
            val next = synchronized(this) {
                if (running >= maxConcurrent) return
                val p = queue.pollLast() ?: return
                running++
                p
            }
            val future = try {
                next.start()
            } catch (e: RuntimeException) {
                CompletableFuture.failedFuture<Any>(e)
            }
            future.whenComplete { _, _ ->
                synchronized(this) { running-- }
                pump()
            }
        }
    }
}

/**
 * 一个界面发出的请求集合：界面关闭时 [cancel] 掉全部未完成请求，之后到达的结果也不再回调。
 */
class RequestScope {
    @Volatile
    var cancelled = false
        private set
    private val futures = HashSet<Future<*>>()

    fun track(future: Future<*>) {
        synchronized(futures) {
            if (cancelled) { future.cancel(true); return }
            futures += future
        }
        if (future is CompletableFuture<*>) future.whenComplete { _, _ -> synchronized(futures) { futures -= future } }
    }

    val pending get() = synchronized(futures) { futures.size }

    fun cancel() {
        val all = synchronized(futures) {
            cancelled = true
            futures.toList().also { futures.clear() }
        }
        all.forEach { it.cancel(true) }
    }
}
