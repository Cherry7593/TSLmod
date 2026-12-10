package cn.zenoxs.tslmod.client.xaero

import cn.zenoxs.tslmod.xaero.RegionPos
import java.io.File
import java.lang.reflect.Constructor
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.nio.file.Files
import java.nio.file.Path
import net.fabricmc.loader.api.FabricLoader
import org.slf4j.LoggerFactory

/**
 * Xaero's World Map 的运行时软接入：只用反射，不在任何签名里引用 Xaero 类型，
 * 未安装时绝不触发类加载。签名不符或调用异常时只记一次日志并停用桥接，不影响游戏。
 * 所有方法都应在客户端主线程调用。
 */
internal object XaeroBridge {
    private val logger = LoggerFactory.getLogger("tslmod/xaero")
    private const val SURFACE = Int.MAX_VALUE
    private const val REASON = "tslmod xaero sync"

    val installed: Boolean by lazy { FabricLoader.getInstance().isModLoaded("xaeroworldmap") }

    @Volatile private var broken = false

    /** 当前 Xaero 多人世界的地表缓存目录。 */
    data class Target(val folder: Path, val worldId: String, val dimId: String, val mwId: String?)

    private class Api(
        val getCurrentSession: Method, val isUsable: Method, val getMapProcessor: Method,
        val isWaitingForWorldUpdate: Method, val isCurrentMapLocked: Method,
        val getCurrentWorldId: Method, val getCurrentDimId: Method, val getCurrentMWId: Method,
        val getMapSaveLoad: Method, val getMapWorld: Method, val getLeafMapRegion: Method, val getGlobalVersion: Method,
        val removeMapRegion: Method,
        val getMainFolder: Method, val getMWSubFolder: Method, val beingSaved: Method,
        val isRegionDetectionComplete: Method, val getCacheFile: Method, val requestLoad: Method,
        val getCurrentDimension: Method, val getCurrentDimensionId: Method,
        val isUsingWorldSave: Method, val getLayeredMapRegions: Method, val getLayer: Method, val addRegionDetection: Method,
        val newRegionDetection: Constructor<*>,
        val getLoadState: Method, val isBeingWritten: Method, val setShouldCache: Method,
        val cleanAndCacheRequestsBlocked: Method, val clearRegion: Method,
        val getParent: Method?, val setShouldCheckForUpdatesRecursive: Method?,
    )

    private val api: Api? by lazy {
        if (!installed) return@lazy null
        try {
            val loader = XaeroBridge::class.java.classLoader
            fun cls(name: String) = Class.forName(name, true, loader)
            val session = cls("xaero.map.WorldMapSession")
            val processor = cls("xaero.map.MapProcessor")
            val saveLoad = cls("xaero.map.file.MapSaveLoad")
            val mapWorld = cls("xaero.map.world.MapWorld")
            val dimension = cls("xaero.map.world.MapDimension")
            val layered = cls("xaero.map.region.LayeredRegionManager")
            val layer = cls("xaero.map.region.MapLayer")
            val detection = cls("xaero.map.file.RegionDetection")
            val regionInfo = cls("xaero.map.file.MapRegionInfo")
            val leveledRegion = cls("xaero.map.region.LeveledRegion")
            val region = cls("xaero.map.region.MapRegion")
            val branchRegion = runCatching { cls("xaero.map.region.BranchLeveledRegion") }.getOrNull()
            val s = String::class.java; val i = Int::class.javaPrimitiveType!!; val b = Boolean::class.javaPrimitiveType!!
            Api(
                session.getMethod("getCurrentSession"), session.getMethod("isUsable"), session.getMethod("getMapProcessor"),
                processor.getMethod("isWaitingForWorldUpdate"), processor.getMethod("isCurrentMapLocked"),
                processor.getMethod("getCurrentWorldId"), processor.getMethod("getCurrentDimId"), processor.getMethod("getCurrentMWId"),
                processor.getMethod("getMapSaveLoad"), processor.getMethod("getMapWorld"),
                processor.getMethod("getLeafMapRegion", i, i, i, b), processor.getMethod("getGlobalVersion"),
                processor.getMethod("removeMapRegion", leveledRegion),
                saveLoad.getMethod("getMainFolder", s, s), saveLoad.getMethod("getMWSubFolder", s, s, s),
                saveLoad.getMethod("beingSaved", dimension, i, i), saveLoad.getMethod("isRegionDetectionComplete"),
                saveLoad.getMethod("getCacheFile", regionInfo, i, b, b), saveLoad.getMethod("requestLoad", region, s, b),
                mapWorld.getMethod("getCurrentDimension"), mapWorld.getMethod("getCurrentDimensionId"),
                dimension.getMethod("isUsingWorldSave"), dimension.getMethod("getLayeredMapRegions"),
                layered.getMethod("getLayer", i), layer.getMethod("addRegionDetection", detection),
                detection.getConstructor(s, s, s, i, i, File::class.java, i, b),
                region.getMethod("getLoadState"), region.getMethod("isBeingWritten"), region.getMethod("setShouldCache", b, s),
                region.getMethod("cleanAndCacheRequestsBlocked"), region.getMethod("clearRegion", processor),
                runCatching { leveledRegion.getMethod("getParent") }.getOrNull(),
                branchRegion?.let { runCatching { it.getMethod("setShouldCheckForUpdatesRecursive", b) }.getOrNull() },
            )
        } catch (t: Throwable) {
            disable("当前 Xaero 世界地图版本的接口与预期不符，小地图同步已停用", t)
            null
        }
    }

    /** Xaero 可用且其当前地图世界正对应 [dimension]（玩家所在维度的 `ResourceKey`）时返回目标目录。 */
    fun target(dimension: Any): Target? = guarded {
        val a = api ?: return@guarded null
        val processor = processor(a) ?: return@guarded null
        val mapWorld = a.getMapWorld(processor) ?: return@guarded null
        if (a.getCurrentDimensionId(mapWorld) != dimension) return@guarded null
        val mapDim = a.getCurrentDimension(mapWorld) ?: return@guarded null
        if (a.isUsingWorldSave(mapDim) == true) return@guarded null
        val saveLoad = a.getMapSaveLoad(processor) ?: return@guarded null
        if (a.isRegionDetectionComplete(saveLoad) != true) return@guarded null
        val worldId = a.getCurrentWorldId(processor) as? String ?: return@guarded null
        val dimId = a.getCurrentDimId(processor) as? String ?: return@guarded null
        val mwId = a.getCurrentMWId(processor) as? String
        val main = (a.getMainFolder(saveLoad, worldId, dimId) as? Path)?.toAbsolutePath()?.normalize() ?: return@guarded null
        val folder = (a.getMWSubFolder(saveLoad, worldId, dimId, mwId) as? Path)?.toAbsolutePath()?.normalize() ?: return@guarded null
        if (!folder.startsWith(main)) return@guarded null
        Target(folder, worldId, dimId, mwId)
    }

    /** 目标区域现在能否安全覆盖：Xaero 没有在存盘、写入或锁缓存（已加载的 state=2 允许写入并安全卸载重载，确保玩家脚下这一圈也能补全）。 */
    fun canWrite(target: Target, dimension: Any, pos: RegionPos): Boolean = guarded {
        val a = api ?: return@guarded false
        if (target(dimension) != target) return@guarded false
        val processor = processor(a) ?: return@guarded false
        val mapDim = a.getCurrentDimension(a.getMapWorld(processor) ?: return@guarded false) ?: return@guarded false
        val saveLoad = a.getMapSaveLoad(processor) ?: return@guarded false
        if (a.beingSaved(saveLoad, mapDim, pos.x, pos.z) != false) return@guarded false
        val region = a.getLeafMapRegion(processor, SURFACE, pos.x, pos.z, false) ?: return@guarded true
        synchronized(region) {
            val state = (a.getLoadState(region) as? Byte)?.toInt() ?: return@guarded false
            a.isBeingWritten(region) == false &&
                a.cleanAndCacheRequestsBlocked(region) == false &&
                (state == 0 || state == 2 || state == 4)
        }
    } ?: false

    /** 写盘后通知 Xaero：作废旧缓存；未载入登记探测、已载入（含玩家脚下 state=2）安全卸载后重新从新文件载入。 */
    fun afterWrite(target: Target, dimension: Any, pos: RegionPos, file: Path) {
        guarded {
            val a = api ?: return@guarded
            if (target(dimension) != target) return@guarded
            val processor = processor(a) ?: return@guarded
            val saveLoad = a.getMapSaveLoad(processor) ?: return@guarded
            val region = a.getLeafMapRegion(processor, SURFACE, pos.x, pos.z, false)
            val detection = a.newRegionDetection.newInstance(
                target.worldId, target.dimId, target.mwId, pos.x, pos.z, file.toFile(), a.getGlobalVersion(processor), true,
            )
            val info = region ?: detection
            (a.getCacheFile(saveLoad, info, SURFACE, false, false) as? File)?.toPath()?.let { cache ->
                Files.deleteIfExists(cache)
                Files.deleteIfExists(cache.resolveSibling("${cache.fileName}.outdated"))
            }
            if (region == null) {
                val mapDim = a.getCurrentDimension(a.getMapWorld(processor) ?: return@guarded) ?: return@guarded
                val layer = a.getLayer(a.getLayeredMapRegions(mapDim) ?: return@guarded, SURFACE) ?: return@guarded
                a.addRegionDetection(layer, detection)
            } else {
                val state = synchronized(region) { (a.getLoadState(region) as? Byte)?.toInt() }
                if (state == 2) {
                    // 玩家脚下/近景区域已载入内存：先阻止回写半空旧数据，安全释放纹理并移出管理器，再登记新文件让下帧完整重载。
                    val parent = a.getParent?.invoke(region)
                    synchronized(region) {
                        a.setShouldCache(region, false, REASON)
                        a.clearRegion(region, processor)
                    }
                    a.removeMapRegion(processor, region)
                    val mapDim = a.getCurrentDimension(a.getMapWorld(processor) ?: return@guarded) ?: return@guarded
                    val layer = a.getLayer(a.getLayeredMapRegions(mapDim) ?: return@guarded, SURFACE) ?: return@guarded
                    a.addRegionDetection(layer, detection)
                    if (parent != null) a.setShouldCheckForUpdatesRecursive?.invoke(parent, true)
                } else {
                    synchronized(region) { a.setShouldCache(region, true, REASON) }
                    if (state == 4) a.requestLoad(saveLoad, region, REASON, false)
                }
            }
        }
    }

    private fun processor(a: Api): Any? {
        val session = a.getCurrentSession(null) ?: return null
        if (a.isUsable(session) != true) return null
        val processor = a.getMapProcessor(session) ?: return null
        if (a.isWaitingForWorldUpdate(processor) != false || a.isCurrentMapLocked(processor) != false) return null
        return processor
    }

    private inline fun <T> guarded(block: () -> T): T? {
        if (broken || !installed) return null
        return try {
            block()
        } catch (e: InvocationTargetException) {
            // Xaero 自身抛错（多为瞬时状态），本次放弃即可，不停用。
            logger.debug("Xaero 调用失败，跳过本次同步", e.targetException)
            null
        } catch (t: ReflectiveOperationException) {
            disable("调用 Xaero 世界地图接口失败，小地图同步已停用", t); null
        } catch (t: LinkageError) {
            disable("调用 Xaero 世界地图接口失败，小地图同步已停用", t); null
        } catch (t: RuntimeException) {
            logger.debug("Xaero 状态读取异常，跳过本次同步", t)
            null
        } catch (t: java.io.IOException) {
            logger.debug("Xaero 缓存清理失败", t)
            null
        }
    }

    private fun disable(message: String, t: Throwable) {
        if (!broken) logger.warn(message, t)
        broken = true
    }

    val usable get() = installed && !broken && api != null
}
