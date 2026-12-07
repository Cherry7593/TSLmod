package cn.zenoxs.tslmod.client.beacon

import cn.zenoxs.tslmod.beacon.BeaconBoundaryGeometry
import cn.zenoxs.tslmod.beacon.BeaconPacket
import cn.zenoxs.tslmod.beacon.BoundaryOutline
import cn.zenoxs.tslmod.beacon.ChunkOffset
import com.mojang.blaze3d.platform.InputConstants
import kotlin.math.abs
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.gizmos.Gizmos
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
//? if >=26.1 {
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
//?} else {
/*import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper
*///?}

/**
 * 世界内 3D 选区外轮廓预览。
 *
 * 用原版 Gizmos（1.21.11 与 26.x 四版同一套 API）在客户端 tick 内提交“每 tick 图元”：原版会在每次 tick 后
 * 收集、并在随后每一帧以深度测试 + 半透明混合绘制，直到下一次 tick 替换——不额外占用渲染事件，也不会闪烁。
 *
 * 只画合并后的外轮廓（[BeaconBoundaryGeometry]）：玩家脚下、信标高度、头顶 12 格三条水平环线，加拐角竖线。
 * 切维度、断线、信标解绑或服务端关闭该会话时自动清除。
 */
internal object BeaconBoundaryRenderer {
    const val LABEL_ON = "世界边界预览：开"
    const val LABEL_OFF = "世界边界预览：关"

    private const val MINT = 0x6FDB8A
    private const val GOLD = 0xFFD84D

    private class Target(
        val beaconKey: String,
        var sessionId: String,
        val dimension: ResourceKey<Level>,
        val chunkX: Int,
        val chunkZ: Int,
        val beaconY: Int,
        var offsets: Set<ChunkOffset>,
        var outline: BoundaryOutline,
    )

    var enabled = false
        private set
    private var target: Target? = null
    /** 最近一次已绑定信标的快照：快捷键在界面关闭后也能据此开启预览。 */
    private var last: Pair<BeaconPacket.Snapshot, ResourceKey<Level>>? = null

    private lateinit var key: KeyMapping

    fun install() {
        val category = KeyMapping.Category.register(Identifier.parse("tslmod:tsl"))
        val mapping = KeyMapping("key.tslmod.beacon_preview", InputConstants.UNKNOWN.value, category)
        //? if >=26.1 {
        key = KeyMappingHelper.registerKeyMapping(mapping)
        //?} else {
        /*key = KeyBindingHelper.registerKeyBinding(mapping)
        *///?}
        ClientTickEvents.END_CLIENT_TICK.register { mc ->
            while (key.consumeClick()) toggleFromKey(mc)
            emit(mc)
        }
    }

    /** 当前预览是否正绑定在这座信标上并处于开启状态。 */
    fun isShowing(snapshot: BeaconPacket.Snapshot) = enabled && target?.beaconKey == snapshot.beaconKey

    /** 工作台里的开关。 */
    fun toggle(snapshot: BeaconPacket.Snapshot): Boolean {
        val mc = Minecraft.getInstance()
        if (isShowing(snapshot)) { enabled = false; return false }
        val dimension = mc.level?.dimension() ?: return false
        bind(snapshot, dimension)
        enabled = true
        return true
    }

    private fun toggleFromKey(mc: Minecraft) {
        val level = mc.level ?: return
        if (enabled) {
            enabled = false
        } else {
            val current = target ?: last?.takeIf { it.second == level.dimension() }?.let { (s, d) -> bind(s, d); target }
            if (current == null || current.dimension != level.dimension()) return
            enabled = true
        }
        BeaconMc.overlay(mc, if (enabled) LABEL_ON else LABEL_OFF)
    }

    private fun bind(snapshot: BeaconPacket.Snapshot, dimension: ResourceKey<Level>) {
        target = Target(snapshot.beaconKey, snapshot.sessionId, dimension, snapshot.beaconChunkX, snapshot.beaconChunkZ, snapshot.beaconY,
            snapshot.selectedOffsets, BeaconBoundaryGeometry.outlineOffsets(snapshot.selectedOffsets, snapshot.beaconChunkX, snapshot.beaconChunkZ))
    }

    /** 每个快照都同步预览：同一座信标更新区块集合；解绑则关闭该信标的预览。 */
    fun onSnapshot(snapshot: BeaconPacket.Snapshot) {
        val dimension = Minecraft.getInstance().level?.dimension()
        if (snapshot.bound && dimension != null) last = snapshot to dimension
        else if (last?.first?.beaconKey == snapshot.beaconKey) last = null
        val t = target ?: return
        if (t.beaconKey != snapshot.beaconKey) return
        if (!snapshot.bound) { clear(); return }
        t.sessionId = snapshot.sessionId
        if (t.offsets != snapshot.selectedOffsets) {
            t.offsets = snapshot.selectedOffsets
            t.outline = BeaconBoundaryGeometry.outlineOffsets(snapshot.selectedOffsets, t.chunkX, t.chunkZ)
        }
    }

    /** 服务端关闭会话：关闭该信标的预览。 */
    fun onClose(sessionId: String) {
        if (target?.sessionId == sessionId) clear()
        if (last?.first?.sessionId == sessionId) last = null
    }

    fun clear() {
        enabled = false
        target = null
    }

    /** 断线 / 频道撤销：连同“最近信标”一起忘掉。 */
    fun reset() {
        clear()
        last = null
    }

    private fun emit(mc: Minecraft) {
        val t = target ?: return
        val level = mc.level
        if (level == null || level.dimension() != t.dimension) { reset(); return }
        if (!enabled || t.outline.isEmpty || !level.tickRateManager().runsNormally()) return
        val player = mc.player ?: return
        val feet = player.y + 0.1
        val head = player.y + 12.0
        val beacon = t.beaconY + 0.5
        val rings = buildList {
            add(Ring(feet, argb(0xB0, MINT), 2.5f))
            if (abs(beacon - feet) >= 1.5 && abs(beacon - head) >= 1.5) add(Ring(beacon, argb(0x99, GOLD), 2f))
            add(Ring(head, argb(0x60, MINT), 1.5f))
        }
        for (s in t.outline.segments) {
            val x1 = s.x1 * 16.0; val z1 = s.z1 * 16.0; val x2 = s.x2 * 16.0; val z2 = s.z2 * 16.0
            for (r in rings) Gizmos.line(Vec3(x1, r.y, z1), Vec3(x2, r.y, z2), r.color, r.width)
        }
        val low = rings.minOf { it.y }; val high = rings.maxOf { it.y }
        val pillar = argb(0x90, GOLD)
        for (c in t.outline.corners) {
            Gizmos.line(Vec3(c.x * 16.0, low, c.z * 16.0), Vec3(c.x * 16.0, high, c.z * 16.0), pillar, 2f)
        }
    }

    private class Ring(val y: Double, val color: Int, val width: Float)

    private fun argb(alpha: Int, rgb: Int) = (alpha shl 24) or rgb
}
