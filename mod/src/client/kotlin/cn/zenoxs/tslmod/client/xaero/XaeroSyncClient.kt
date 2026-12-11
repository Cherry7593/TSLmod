package cn.zenoxs.tslmod.client.xaero

import cn.zenoxs.tslmod.client.TslModClient
import cn.zenoxs.tslmod.xaero.MergeMode
import cn.zenoxs.tslmod.xaero.PreparedRegion
import cn.zenoxs.tslmod.xaero.RegionPos
import cn.zenoxs.tslmod.xaero.XaeroHttpFetcher
import cn.zenoxs.tslmod.xaero.XaeroRegionFiles
import cn.zenoxs.tslmod.xaero.XaeroRegionMath
import cn.zenoxs.tslmod.xaero.XaeroSyncCodec
import cn.zenoxs.tslmod.xaero.XaeroSyncContext
import cn.zenoxs.tslmod.xaero.XaeroSyncEngine
import cn.zenoxs.tslmod.xaero.XaeroSyncPacket
import cn.zenoxs.tslmod.xaero.XaeroSyncSession
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry
//? if >=26.1 {
import net.fabricmc.fabric.api.client.networking.v1.ServerboundPlayChannelEvents as ChannelEvents
//?} else {
/*import net.fabricmc.fabric.api.client.networking.v1.C2SPlayChannelEvents as ChannelEvents
*///?}
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier
import org.slf4j.LoggerFactory

private class XaeroSyncPayload(val bytes: ByteArray) : CustomPacketPayload {
    override fun type() = TYPE
    companion object {
        val TYPE = CustomPacketPayload.Type<XaeroSyncPayload>(Identifier.parse(XaeroSyncCodec.CHANNEL))
        val CODEC: StreamCodec<RegistryFriendlyByteBuf, XaeroSyncPayload> = StreamCodec.of(
            { buf, packet -> buf.writeBytes(packet.bytes) },
            { buf ->
                val size = buf.readableBytes()
                val bytes = if (size <= XaeroSyncCodec.MAX_IN) ByteArray(size).also(buf::readBytes) else {
                    buf.skipBytes(size)
                    byteArrayOf()
                }
                XaeroSyncPayload(bytes)
            },
        )
    }
}

/**
 * `tsl:xaero_sync` v1 客户端：服务端宣告频道后发 `hello`，收到 `config` 后在后台静默拉取玩家周围的
 * Xaero 区域并写入当前地图缓存目录。全程不发聊天提示；断线、切服、切维度立刻取消进行中的任务。
 */
object XaeroSyncClient {
    private val logger = LoggerFactory.getLogger("tslmod/xaero")
    private val session = XaeroSyncSession<ClientPacketListener>()
    private lateinit var engine: XaeroSyncEngine

    /** 当前连接上服务端下发的开启配置；null 表示未收到或服务端未开启。 */
    var serverConfig: XaeroSyncPacket.Config? = null
        private set

    private data class Round(val context: XaeroSyncContext, val dimension: Any, val target: XaeroBridge.Target)
    private data class PlanKey(val dimension: Any, val center: RegionPos, val target: XaeroBridge.Target?, val radius: Int)

    private var round: Round? = null
    private var lastPlan: PlanKey? = null
    private var forcePlan = false
    private var cooldown = 0
    private var retryBlockedCount = 0

    fun install(version: String) {
        //? if >=26.1 {
        PayloadTypeRegistry.clientboundPlay().register(XaeroSyncPayload.TYPE, XaeroSyncPayload.CODEC)
        PayloadTypeRegistry.serverboundPlay().register(XaeroSyncPayload.TYPE, XaeroSyncPayload.CODEC)
        //?} else {
        /*PayloadTypeRegistry.playS2C().register(XaeroSyncPayload.TYPE, XaeroSyncPayload.CODEC)
        PayloadTypeRegistry.playC2S().register(XaeroSyncPayload.TYPE, XaeroSyncPayload.CODEC)
        *///?}

        val threads = AtomicInteger()
        val factory = ThreadFactory { r ->
            Thread(r, "TSLmod-XaeroSync-${threads.incrementAndGet()}").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        }
        val executor = ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS, LinkedBlockingQueue(), factory).apply { allowCoreThreadTimeOut(true) }
        engine = XaeroSyncEngine(XaeroHttpFetcher("TSLmod/$version"), executor, ::onPrepared)

        // Fabric 在客户端主线程调用 play 接收器；旧连接的回包一律丢弃。
        ClientPlayNetworking.registerGlobalReceiver(XaeroSyncPayload.TYPE) { payload, ctx ->
            if (session.receivingFrom(ctx.client().connection)) XaeroSyncCodec.decode(payload.bytes)?.let(::onConfig)
        }
        fun hello(): Boolean {
            val bytes = XaeroSyncCodec.hello(version, XaeroBridge.installed) ?: return false
            if (!ClientPlayNetworking.canSend(XaeroSyncPayload.TYPE)) return false
            ClientPlayNetworking.send(XaeroSyncPayload(bytes))
            return true
        }
        ClientPlayConnectionEvents.JOIN.register { handler, _, _ ->
            clear()
            session.join(handler, ::hello)
        }
        // Paper 可能在 JOIN 之后才宣告频道。
        ChannelEvents.REGISTER.register { handler, _, client, ids ->
            if (XaeroSyncPayload.TYPE.id() in ids) client.execute { session.register(handler, ::hello) }
        }
        ChannelEvents.UNREGISTER.register { handler, _, client, ids ->
            if (XaeroSyncPayload.TYPE.id() in ids) client.execute { if (session.unregister(handler)) clear() }
        }
        ClientPlayConnectionEvents.DISCONNECT.register { handler, client ->
            // 作废与提交都在主线程串行执行：断线之后排到的提交回调会看到 round 已清空而丢弃。
            client.execute { if (session.disconnect(handler)) clear() }
        }
        ClientTickEvents.END_CLIENT_TICK.register { tick(it) }
    }

    private fun onConfig(packet: XaeroSyncPacket) {
        clear()
        serverConfig = packet as? XaeroSyncPacket.Config
        forcePlan = serverConfig != null
    }

    private fun clear() {
        engine.reset()
        serverConfig = null
        round = null
        lastPlan = null
        forcePlan = false
        retryBlockedCount = 0
    }

    /** 当前是否满足同步条件：装了 Xaero、玩家开启、服务端开启。 */
    val active get() = XaeroBridge.installed && TslModClient.config.xaero.enabled && serverConfig != null

    val queued get() = if (::engine.isInitialized) engine.queued else 0

    /** 当前维度已由同步器补全的区域数。 */
    fun completedHere(): Int {
        val cfg = serverConfig ?: return 0
        val dim = Minecraft.getInstance().level?.dimension()?.identifier()?.toString()?.let { cfg.dimensions[it] } ?: return 0
        return engine.completed(cfg.serverId, dim)
    }

    /** `/tslxaero sync`：清掉“同一中心不重复规划”的记忆并在下一 tick 立即规划。 */
    fun requestSync() {
        lastPlan = null
        forcePlan = true
        cooldown = 0
        retryBlockedCount = 0
    }

    /** 玩家关闭自动同步：取消进行中的任务，保留服务端配置以便重新开启。 */
    fun onToggled(enabled: Boolean) {
        if (enabled) requestSync() else {
            engine.cancel()
            round = null
            lastPlan = null
        }
    }

    private fun tick(mc: Minecraft) {
        if (!active) return
        val level = mc.level
        // 切维度（或退出世界）立刻作废旧轮次，不等冷却、也不等 Xaero 就绪。
        round?.let { if (level == null || it.dimension != level.dimension()) { engine.cancel(); round = null; lastPlan = null; cooldown = 0 } }
        if (cooldown > 0) { cooldown--; return }
        if (level == null) return
        val player = mc.player ?: return
        val cfg = serverConfig ?: return
        val dimension: Any = level.dimension()
        val center = XaeroRegionMath.regionOf(player.blockX, player.blockZ)
        val radius = XaeroRegionMath.effectiveRadius(TslModClient.config.xaero.radius, cfg.defaultRadius)
        val previous = lastPlan
        // 若上一轮有区域因瞬时网络失败/退避被跳过且退避已到期，自动补拉一次，避免脚下中心出现空洞。
        if (!forcePlan && engine.queued == 0 && engine.consumeDueRetry()) {
            forcePlan = true
        }
        // 中心区域、维度与半径都没变时什么也不做；只有跨区、切维度、新配置、自动补拉或手动同步才规划。
        if (!forcePlan && previous != null && previous.dimension == dimension && previous.center == center && previous.radius == radius) return
        cooldown = 20 // 每秒至多尝试一次，Xaero 未就绪时也不会每 tick 反射。

        val remoteDim = cfg.dimensions[level.dimension().identifier().toString()]
        if (remoteDim == null) {
            if (round != null) { engine.cancel(); round = null }
            lastPlan = PlanKey(dimension, center, null, radius)
            forcePlan = false
            return
        }
        val target = XaeroBridge.target(dimension) ?: return // Xaero 尚未就绪，下一秒再试。
        val settings = TslModClient.config.xaero
        val mode = MergeMode.of(settings.mergeMode)
        var current = round
        if (current == null || current.dimension != dimension || current.target != target ||
            current.context.dim != remoteDim || current.context.mode != mode || current.context.overwriteOlderLocal != settings.overwriteOlderLocal ||
            current.context.generation != engine.currentGeneration
        ) {
            // 维度或 Xaero 目录变了：作废旧代际，绝不把旧维度的图写进新目录。
            val generation = engine.cancel()
            val context = XaeroSyncContext(generation, cfg.serverId, cfg.baseUrl, remoteDim, target.folder, mode, settings.overwriteOlderLocal)
            current = Round(context, dimension, target)
            round = current
        }
        val scheduled = engine.plan(current.context, center, radius)
        if (scheduled > 0) logger.debug("小地图同步：以 {} 为中心排队 {} 个区域", center, scheduled)
        lastPlan = PlanKey(dimension, center, target, radius)
        forcePlan = false
    }

    /** 工作线程回调：切回主线程确认 Xaero 允许写入后再原子提交，并通知 Xaero 刷新。 */
    private fun onPrepared(prepared: PreparedRegion) {
        val mc = Minecraft.getInstance()
        mc.execute {
            val current = round
            if (current == null || current.context != prepared.context || !active || mc.level?.dimension() != current.dimension) {
                engine.discard(prepared)
                return@execute
            }
            if (!XaeroBridge.canWrite(current.target, current.dimension, prepared.pos)) {
                engine.discard(prepared)
                // 区域瞬间正被 Xaero 存盘/加载/刷缓存时，短暂退避后自动重试，同一轮多个区域并发撞忙只计 1 次。
                if (!forcePlan && retryBlockedCount < 10) {
                    retryBlockedCount++
                    forcePlan = true
                    cooldown = 60
                }
                return@execute
            }
            if (engine.commit(prepared)) {
                retryBlockedCount = 0
                val file = current.target.folder.resolve(XaeroRegionFiles.fileName(prepared.pos))
                XaeroBridge.afterWrite(current.target, current.dimension, prepared.pos, file)
            } else if (!forcePlan && retryBlockedCount < 10) {
                // 下载期间本地文件刚被 Xaero 自动存盘改动：短暂退避后重走区块级合并补齐。
                retryBlockedCount++
                forcePlan = true
                cooldown = 60
            }
        }
    }
}
