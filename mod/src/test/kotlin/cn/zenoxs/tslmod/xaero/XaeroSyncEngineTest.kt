package cn.zenoxs.tslmod.xaero

import cn.zenoxs.tslmod.xaero.XaeroTestZips.region
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

private class DirectExecutor : AbstractExecutorService() {
    override fun execute(command: Runnable) = command.run()
    override fun shutdown() {}
    override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
    override fun isShutdown() = false
    override fun isTerminated() = false
    override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
}

class XaeroSyncEngineTest {
    @TempDir
    lateinit var dir: Path

    private val base = "https://map.test/xaero"
    private val responses = HashMap<String, FetchResult>()
    private val requests = ArrayList<String>()
    private val fetcher = XaeroFetcher { url, max ->
        requests += url
        val r = responses[url] ?: FetchResult.NotFound
        if (r is FetchResult.Ok && r.bytes.size > max) FetchResult.Failed("too large") else r
    }
    private var now = 1_000_000L
    private val prepared = ArrayList<PreparedRegion>()
    private var autoCommit = true
    private lateinit var engine: XaeroSyncEngine

    private fun engine(): XaeroSyncEngine {
        engine = XaeroSyncEngine(fetcher, DirectExecutor(), { p -> prepared += p; if (autoCommit) engine.commit(p) }, { now })
        return engine
    }

    private fun context(e: XaeroSyncEngine, mode: MergeMode = MergeMode.SMART, overwrite: Boolean = true) =
        XaeroSyncContext(e.currentGeneration, "tsl_main", base, "overworld", dir, mode, overwrite)

    private fun bucket(b: RegionPos, regions: Map<RegionPos, Pair<Long, ByteArray>>) {
        val body = regions.entries.joinToString(",") { (p, v) -> "\"${p.key}\":{\"t\":${v.first},\"s\":${v.second.size}}" }
        responses["$base/overworld/buckets/${b.x}_${b.z}.json"] =
            FetchResult.Ok("""{"v":1,"dim":"overworld","bx":${b.x},"bz":${b.z},"regions":{$body}}""".encodeToByteArray())
        regions.forEach { (p, v) -> responses["$base/overworld/regions/${p.key}.zip"] = FetchResult.Ok(v.second) }
    }

    private fun file(p: RegionPos) = dir.resolve(XaeroRegionFiles.fileName(p))

    @Test
    fun `fills missing regions in priority order and records metadata`() {
        val e = engine()
        val a = RegionPos(5, 5); val b = RegionPos(6, 5); val c = RegionPos(6, 6)
        val zipA = region(1); val zipB = region(2); val zipC = region(3)
        bucket(RegionPos(0, 0), mapOf(a to (100L to zipA), b to (200L to zipB), c to (300L to zipC)))
        assertEquals(9, e.plan(context(e), a, 1))
        assertEquals(listOf(a, b, c), prepared.map { it.pos })
        assertArrayEquals(zipA, Files.readAllBytes(file(a)))
        assertEquals(200_000L, Files.getLastModifiedTime(file(b)).toMillis())
        assertEquals(3, e.completed("tsl_main", "overworld"))
        assertEquals(0, e.queued)
        // 桶索引只请求一次（同桶 9 个区域共享缓存）
        assertEquals(1, requests.count { it.endsWith(".json") })
        val meta = XaeroSyncMetadata.load(dir)
        assertEquals(SyncedRecord(300, 300_000, zipC.size.toLong()), meta.get("tsl_main", "overworld", c))
        assertFalse(Files.list(dir).use { s -> s.anyMatch { it.fileName.toString().endsWith(".tmp") } })
    }

    @Test
    fun `smart mode keeps player maps and updates synced ones`() {
        val e = engine()
        val synced = RegionPos(0, 0); val player = RegionPos(1, 0); val stale = RegionPos(2, 0)
        bucket(RegionPos(0, 0), mapOf(synced to (100L to region(1)), player to (100L to region(2)), stale to (100L to region(3))))
        e.plan(context(e), synced, 0)
        // 玩家本地探索生成且比服务端新
        Files.writeString(file(player), "player")
        Files.setLastModifiedTime(file(player), FileTime.fromMillis(200_000))
        // 玩家本地旧图，明显早于服务端
        Files.writeString(file(stale), "stale")
        Files.setLastModifiedTime(file(stale), FileTime.fromMillis(1_000))
        e.plan(context(e), player, 1)
        assertEquals("player", Files.readString(file(player)))
        assertArrayEquals(region(3), Files.readAllBytes(file(stale)))

        // 服务端更新 synced：未被改动 → 更新
        e.reset()
        val newer = region(9)
        bucket(RegionPos(0, 0), mapOf(synced to (150L to newer), player to (100L to region(2)), stale to (100L to region(3))))
        e.plan(context(e), synced, 0)
        assertArrayEquals(newer, Files.readAllBytes(file(synced)))
        assertEquals(150_000L, Files.getLastModifiedTime(file(synced)).toMillis())
    }

    @Test
    fun `missing_only and overwrite flag never touch existing files`() {
        val e = engine()
        val p = RegionPos(0, 0)
        bucket(RegionPos(0, 0), mapOf(p to (100L to region(1))))
        Files.writeString(file(p), "mine")
        Files.setLastModifiedTime(file(p), FileTime.fromMillis(0))
        e.plan(context(e, MergeMode.MISSING_ONLY), p, 0)
        e.cancel()
        e.plan(context(e, overwrite = false), p, 0)
        assertEquals("mine", Files.readString(file(p)))
        assertTrue(requests.none { it.endsWith(".zip") })
    }

    @Test
    fun `stale generation results are discarded`() {
        autoCommit = false
        val e = engine()
        val p = RegionPos(0, 0)
        bucket(RegionPos(0, 0), mapOf(p to (100L to region(1))))
        val old = context(e)
        e.plan(old, p, 0)
        assertEquals(1, prepared.size)
        assertEquals(1, e.queued)
        e.reset() // 断线 / 切服
        assertEquals(0, e.queued)
        assertFalse(e.commit(prepared.single()))
        assertFalse(Files.exists(file(p)))
        assertFalse(Files.exists(prepared.single().temp))
        assertEquals(0, e.plan(old, p, 0)) // 旧上下文不能再排队
    }

    @Test
    fun `re-checks local state at commit time`() {
        autoCommit = false
        val e = engine()
        val p = RegionPos(0, 0)
        bucket(RegionPos(0, 0), mapOf(p to (100L to region(1))))
        e.plan(context(e), p, 0)
        // 下载期间 Xaero 自己存了一份更新的图
        Files.writeString(file(p), "fresh")
        Files.setLastModifiedTime(file(p), FileTime.fromMillis(500_000))
        assertFalse(e.commit(prepared.single()))
        assertEquals("fresh", Files.readString(file(p)))
        assertEquals(0, e.queued)
    }

    @Test
    fun `discard releases the slot so a later round can retry`() {
        autoCommit = false
        val e = engine()
        val p = RegionPos(0, 0)
        bucket(RegionPos(0, 0), mapOf(p to (100L to region(1))))
        e.plan(context(e), p, 0)
        assertEquals(0, e.plan(context(e), p, 0)) // 同代去重
        e.discard(prepared.single())
        assertEquals(0, e.queued)
        assertEquals(1, e.plan(context(e), p, 0))
    }

    @Test
    fun `overlapping generations never share a temp file`() {
        autoCommit = false
        val e = engine()
        val p = RegionPos(0, 0)
        bucket(RegionPos(0, 0), mapOf(p to (100L to region(1))))
        e.plan(context(e), p, 0)
        val old = prepared.single()
        e.cancel() // 切维度后又回来：新代际同坐标
        assertEquals(1, e.plan(context(e), p, 0))
        assertEquals(1, prepared.size) // 旧任务仍持有临时文件，新任务跳过
        assertTrue(Files.exists(old.temp))
        e.discard(old)
        assertFalse(Files.exists(old.temp))
        e.plan(context(e), p, 0)
        assertEquals(2, prepared.size)
        assertTrue(e.commit(prepared.last()))
    }

    @Test
    fun `late bucket responses after reset are not cached`() {
        lateinit var e: XaeroSyncEngine
        var resetDuringFetch = true
        val slow = XaeroFetcher { url, _ ->
            requests += url
            if (resetDuringFetch) { resetDuringFetch = false; e.reset() }
            FetchResult.NotFound
        }
        e = XaeroSyncEngine(slow, DirectExecutor(), { p -> e.commit(p) }, { now })
        e.plan(context(e), RegionPos(0, 0), 0)
        e.plan(context(e), RegionPos(0, 0), 0)
        e.plan(context(e), RegionPos(0, 0), 0)
        assertEquals(2, requests.size) // 第一次的迟到 404 没进新会话缓存；第二次的进了
    }

    @Test
    fun `moving away drops queued work outside the new window`() {
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
        val gate = java.util.concurrent.CountDownLatch(1)
        try {
            val blocking = XaeroFetcher { _, _ -> gate.await(); FetchResult.NotFound }
            val e = XaeroSyncEngine(blocking, pool, { p -> p.temp }, { now })
            e.plan(XaeroSyncContext(e.currentGeneration, "tsl_main", base, "overworld", dir, MergeMode.SMART, true), RegionPos(0, 0), 2)
            assertEquals(25, e.queued)
            e.plan(XaeroSyncContext(e.currentGeneration, "tsl_main", base, "overworld", dir, MergeMode.SMART, true), RegionPos(100, 100), 0)
            assertTrue(e.queued <= 2, "queued=${e.queued}") // 旧窗口里还没开始的任务被撤掉
        } finally {
            gate.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun `missing buckets are cached and failures back off`() {
        val e = engine()
        e.plan(context(e), RegionPos(0, 0), 0)
        e.plan(context(e), RegionPos(0, 0), 0)
        assertEquals(1, requests.size) // 404 空桶被缓存
        now += 60_000
        e.plan(context(e), RegionPos(0, 0), 0)
        assertEquals(2, requests.size)

        val failing = RegionPos(32, 32)
        responses["$base/overworld/buckets/2_2.json"] = FetchResult.Failed("boom")
        e.plan(context(e), failing, 0)
        e.plan(context(e), failing, 0)
        assertEquals(3, requests.size) // 退避期内不重试
        now += 5_000
        e.plan(context(e), failing, 0)
        assertEquals(4, requests.size)
        now += 5_000
        e.plan(context(e), failing, 0)
        assertEquals(4, requests.size) // 第二次失败后等待翻倍
    }

    @Test
    fun `size mismatch and corrupt zips are rejected`() {
        val e = engine()
        val p = RegionPos(0, 0); val q = RegionPos(1, 0)
        bucket(RegionPos(0, 0), mapOf(p to (100L to region(1)), q to (100L to region(2))))
        responses["$base/overworld/regions/0_0.zip"] = FetchResult.Ok(region(1) + byteArrayOf(0))
        val bad = "x".repeat(region(2).size).encodeToByteArray()
        responses["$base/overworld/regions/1_0.zip"] = FetchResult.Ok(bad)
        e.plan(context(e), p, 1)
        assertFalse(Files.exists(file(p)))
        assertFalse(Files.exists(file(q)))
        assertEquals(0, e.completed("tsl_main", "overworld"))
        assertFalse(Files.list(dir).use { s -> s.anyMatch { it.fileName.toString().endsWith(".tmp") } })
    }

    @Test
    fun `http fetcher reads loopback server with limits`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val payload = region(5)
        server.createContext("/ok") { ex -> ex.sendResponseHeaders(200, payload.size.toLong()); ex.responseBody.use { it.write(payload) } }
        server.createContext("/big") { ex -> ex.sendResponseHeaders(200, 0); ex.responseBody.use { it.write(ByteArray(4096)) } }
        server.createContext("/err") { ex -> ex.sendResponseHeaders(500, -1); ex.close() }
        server.createContext("/redirect") { ex -> ex.responseHeaders.add("Location", "http://example.com/x"); ex.sendResponseHeaders(302, -1); ex.close() }
        server.start()
        try {
            val http = XaeroHttpFetcher("TSLmod/test")
            val root = "http://127.0.0.1:${server.address.port}"
            val ok = http.get("$root/ok", 1 shl 20)
            assertTrue(ok is FetchResult.Ok && ok.bytes.contentEquals(payload))
            assertEquals(FetchResult.NotFound, http.get("$root/missing", 1024))
            assertTrue(http.get("$root/big", 1024) is FetchResult.Failed)
            assertTrue(http.get("$root/err", 1024) is FetchResult.Failed)
            assertTrue(http.get("$root/redirect", 1024) is FetchResult.Failed)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `transient bucket failure schedules retry so skipped inner regions recover`() {
        val e = engine()
        val p = RegionPos(0, 0)
        val bucketUrl = "$base/overworld/buckets/0_0.json"
        responses[bucketUrl] = FetchResult.Failed("timeout")
        responses["$base/overworld/regions/0_0.zip"] = FetchResult.Ok(region(1))
        e.plan(context(e), p, 0)
        assertFalse(Files.exists(file(p)))
        assertFalse(e.consumeDueRetry(), "退避未到期前不应触发重试")

        now += 5_000L
        assertTrue(e.consumeDueRetry(), "退避到期后应触发一次补拉")
        assertFalse(e.consumeDueRetry(), "消费后不应重复触发")

        bucket(RegionPos(0, 0), mapOf(p to (1_700_000_000L to region(1))))
        e.plan(context(e), p, 0)
        assertTrue(Files.exists(file(p)))
    }

    @Test
    fun `merges missing chunks into newer partial local region and skips re-download afterward`() {
        val e = engine()
        val p = RegionPos(0, 0)
        // 本地由 MC 26.3 Xaero 刚存了一份仅含脚下 (0,0) 区块的较新本地图（mtime 比服务端更新）
        val localPartial = XaeroRegionMergerTest.buildXaeroZip(
            major = 8,
            minor = 8,
            chunks = mapOf((0 to 0) to XaeroRegionMergerTest.Companion.SampleTile("minecraft:oak_log")),
        )
        Files.write(file(p), localPartial)
        Files.setLastModifiedTime(file(p), FileTime.fromMillis(500_000L))

        // 服务端提供 v7.8 完整区（含 (0,0) 与缺失的 (1,0)、(2,0)），mtime 早于本地
        val remoteFull = XaeroRegionMergerTest.buildXaeroZip(
            major = 7,
            minor = 8,
            chunks = mapOf(
                (0 to 0) to XaeroRegionMergerTest.Companion.SampleTile("minecraft:dirt"),
                (1 to 0) to XaeroRegionMergerTest.Companion.SampleTile("minecraft:stone"),
                (2 to 0) to XaeroRegionMergerTest.Companion.SampleTile("minecraft:sand"),
            ),
        )
        bucket(RegionPos(0, 0), mapOf(p to (100L to remoteFull)))

        e.plan(context(e), p, 0)
        assertEquals(3, XaeroRegionMerger.countChunks(file(p)), "应合并补全缺失的 2 个区块")
        assertEquals(500_000L, Files.getLastModifiedTime(file(p)).toMillis(), "合并后应保留本地较新的 mtime")
        assertEquals(1, requests.count { it.endsWith(".zip") })

        // 即使 Xaero 随后再次改写该文件（mtime/size 变化），因 record.t >= remote.t，下一轮绝不重复下载
        Files.setLastModifiedTime(file(p), FileTime.fromMillis(600_000L))
        e.cancel()
        e.plan(context(e), p, 0)
        assertEquals(1, requests.count { it.endsWith(".zip") })
    }
}
