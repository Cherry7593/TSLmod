package cn.zenoxs.tslmod.client.beacon

import cn.zenoxs.tslmod.beacon.BeaconTerrainCache
import cn.zenoxs.tslmod.beacon.BeaconTerrainColor
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.level.material.MapColor
import org.slf4j.LoggerFactory

/**
 * 客户端地形底图：采样已加载区块的顶层地图色 + 坡度明暗，写入 [BeaconTerrainCache]。
 *
 * - 区块加载时入队，客户端每 tick 最多采样 [PER_TICK] 个，零掉帧；
 * - 每 2 秒把玩家脚下 3×3 区块重新入队，方块改动会慢慢刷新进缓存；
 * - 打开信标界面时立即同步采样 25×25 内当前已加载的区块；
 * - 切换世界/维度、断线和每 30 秒（有改动时）在后台线程原子落盘。
 */
internal object BeaconTerrain {
    private const val PER_TICK = 4
    private const val REFRESH_TICKS = 40
    private const val SAVE_TICKS = 600
    /** 打开界面时，近期已采样过的区块不重复同步采样（单位：tick）。 */
    private const val FRESH_TICKS = 200

    private val logger = LoggerFactory.getLogger("tslmod")
    private var started = false
    /** 读写都在这一条线程上串行：切回同一缓存文件时，读取一定排在尚未完成的写盘之后。 */
    private val io: ExecutorService by lazy {
        started = true
        Executors.newSingleThreadExecutor { Thread(it, "TSLmod-beacon-terrain").apply { isDaemon = true } }
    }

    private var level: ClientLevel? = null
    private var path: Path? = null
    var cache: BeaconTerrainCache = BeaconTerrainCache()
        private set
    private val queue = LinkedHashSet<Long>()
    private val sampledAt = HashMap<Long, Long>()
    private var ticks = 0L

    fun install() {
        ClientChunkEvents.CHUNK_LOAD.register { level, chunk ->
            ensureLevel(level)
            queue.add(key(chunk))
        }
        ClientChunkEvents.CHUNK_UNLOAD.register { level, chunk ->
            if (level === this.level) queue.remove(key(chunk))
        }
        ClientTickEvents.END_CLIENT_TICK.register { mc -> tick(mc) }
        ClientPlayConnectionEvents.DISCONNECT.register { _, client -> client.execute { ensureLevel(null) } }
        ClientLifecycleEvents.CLIENT_STOPPING.register { _ ->
            save()
            if (started) {
                io.shutdown()
                try { io.awaitTermination(2, TimeUnit.SECONDS) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            }
        }
    }

    private fun key(chunk: LevelChunk) = BeaconTerrainCache.key(chunk.pos.minBlockX shr 4, chunk.pos.minBlockZ shr 4)

    private fun tick(mc: Minecraft) {
        val level = mc.level
        ensureLevel(level)
        if (level == null) return
        ticks++
        var budget = PER_TICK
        val it = queue.iterator()
        while (budget > 0 && it.hasNext()) {
            val k = it.next(); it.remove()
            val cx = (k shr 32).toInt(); val cz = k.toInt()
            val chunk = loaded(level, cx, cz) ?: continue
            sample(level, chunk, cx, cz)
            budget--
        }
        val player = mc.player
        if (player != null && ticks % REFRESH_TICKS == 0L) {
            val pcx = player.blockPosition().x shr 4; val pcz = player.blockPosition().z shr 4
            for (dz in -1..1) for (dx in -1..1) queue.add(BeaconTerrainCache.key(pcx + dx, pcz + dz))
        }
        if (ticks % SAVE_TICKS == 0L) save()
    }

    /** 同步采样以 ([cx], [cz]) 为中心、半径 [radius] 内当前已加载的区块（打开界面时调用）。 */
    fun sampleAround(cx: Int, cz: Int, radius: Int) {
        val mc = Minecraft.getInstance()
        val level = mc.level ?: return
        ensureLevel(level)
        for (z in cz - radius..cz + radius) for (x in cx - radius..cx + radius) {
            val k = BeaconTerrainCache.key(x, z)
            val last = sampledAt[k]
            if (last != null && ticks - last < FRESH_TICKS) continue
            val chunk = loaded(level, x, z) ?: continue
            sample(level, chunk, x, z)
            queue.remove(k)
        }
    }

    private fun loaded(level: ClientLevel, cx: Int, cz: Int): LevelChunk? =
        level.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false)

    private fun ensureLevel(next: ClientLevel?) {
        if (next === level) return
        save()
        level = next
        queue.clear()
        sampledAt.clear()
        if (next == null) { path = null; cache = BeaconTerrainCache(); return }
        val file = try {
            FabricLoader.getInstance().configDir.resolve("tslmod/beacon-terrain-cache")
                .resolve(BeaconTerrainCache.fileName(serverId(), next.dimension().identifier().toString()))
        } catch (e: RuntimeException) {
            logger.debug("无法确定信标地形缓存路径", e); null
        }
        path = file
        cache = file?.let(::load) ?: BeaconTerrainCache()
    }

    private fun load(file: Path): BeaconTerrainCache = try {
        io.submit<BeaconTerrainCache> { BeaconTerrainCache.load(file) }.get(5, TimeUnit.SECONDS)
    } catch (e: ExecutionException) {
        logger.debug("无法读取信标地形缓存 {}", file, e); BeaconTerrainCache()
    } catch (e: java.util.concurrent.TimeoutException) {
        logger.debug("读取信标地形缓存超时 {}", file, e); BeaconTerrainCache()
    } catch (e: java.util.concurrent.RejectedExecutionException) {
        BeaconTerrainCache()
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt(); BeaconTerrainCache()
    }

    private fun serverId(): String {
        val mc = Minecraft.getInstance()
        mc.currentServer?.ip?.takeIf { it.isNotBlank() }?.let { return "server:$it" }
        val local = mc.singleplayerServer?.worldData?.levelName
        return if (local != null) "local:$local" else "unknown"
    }

    private fun save() {
        val file = path ?: return
        if (!cache.dirty) return
        val bytes = cache.encode()
        if (started && io.isShutdown) return
        io.execute {
            try {
                BeaconTerrainCache.writeAtomic(file, bytes)
            } catch (e: IOException) {
                logger.debug("无法写入信标地形缓存 {}", file, e)
            } catch (e: SecurityException) {
                logger.debug("无法写入信标地形缓存 {}", file, e)
            }
        }
    }

    private fun sample(level: ClientLevel, chunk: LevelChunk, cx: Int, cz: Int) {
        val ceiling = level.dimensionType().hasCeiling()
        val minY = level.minY
        val top = level.maxY
        val pos = BlockPos.MutableBlockPos()
        val pixels = IntArray(BeaconTerrainCache.PIXELS)
        val heights = IntArray(BeaconTerrainCache.PIXELS)
        val north = loaded(level, cx, cz - 1)
        val baseX = cx shl 4; val baseZ = cz shl 4
        for (sz in 0 until 8) for (sx in 0 until 8) {
            val wx = baseX + sx * 2; val wz = baseZ + sz * 2
            val i = sz * 8 + sx
            val y = surface(level, chunk, wx, wz, ceiling, minY, top, pos)
            heights[i] = y
            if (y < minY) continue // 空柱（虚空）：保持透明，按“未记录”画。
            pos.set(wx, y, wz)
            val state = chunk.getBlockState(pos)
            val color = state.getMapColor(level, pos)
            val shade = if (color == MapColor.WATER) {
                var depth = 1
                while (depth < 10 && y - depth >= minY &&
                    chunk.getBlockState(pos.set(wx, y - depth, wz)).getMapColor(level, pos) == MapColor.WATER) depth++
                BeaconTerrainColor.waterDepth(depth, sx, sz)
            } else {
                val northY = if (sz > 0) heights[i - 8]
                else north?.let { surface(level, it, wx, wz - 2, ceiling, minY, top, pos) } ?: y
                BeaconTerrainColor.slope(y, northY)
            }
            pixels[i] = BeaconTerrainColor.shade(color.col, shade)
        }
        cache.put(cx, cz, pixels)
        if (sampledAt.size >= BeaconTerrainCache.DEFAULT_CAPACITY) sampledAt.clear()
        sampledAt[BeaconTerrainCache.key(cx, cz)] = ticks
    }

    /**
     * 找采样柱的地表方块 Y；找不到返回 `minY - 1`。
     * - 主世界/末地：从 `WORLD_SURFACE` 高度图向下跳过没有地图色的方块（草丛、玻璃等）；
     * - 有顶棚的维度（下界）：从 `min(126, maxY)` 向下先穿过基岩顶棚找到空气，再找下方第一块实体方块。
     */
    private fun surface(level: ClientLevel, chunk: LevelChunk, wx: Int, wz: Int, ceiling: Boolean, minY: Int, top: Int, pos: BlockPos.MutableBlockPos): Int {
        var y: Int
        if (ceiling) {
            y = minOf(126, top)
            while (y > minY && !chunk.getBlockState(pos.set(wx, y, wz)).isAir) y--
            while (y > minY && chunk.getBlockState(pos.set(wx, y, wz)).isAir) y--
            if (y <= minY) return minY - 1
        } else {
            y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, wx and 15, wz and 15)
        }
        var steps = 0
        while (y >= minY && steps < 64) {
            val state = chunk.getBlockState(pos.set(wx, y, wz))
            if (!state.isAir && state.getMapColor(level, pos) != MapColor.NONE) return y
            y--; steps++
        }
        return minY - 1
    }
}
