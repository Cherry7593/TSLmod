package cn.zenoxs.tslmod.xaero

import kotlin.math.abs
import kotlin.math.max

/** Xaero 区域坐标（512×512 方块）或桶坐标（16×16 区域），视上下文而定。 */
data class RegionPos(val x: Int, val z: Int) {
    val key get() = "${x}_$z"
}

object XaeroRegionMath {
    const val MAX_RADIUS = 6
    const val DEFAULT_RADIUS = 2
    const val BUCKET_SIZE = 16

    fun regionOf(block: Int) = block shr 9
    fun regionOf(blockX: Int, blockZ: Int) = RegionPos(regionOf(blockX), regionOf(blockZ))
    fun bucketOf(region: RegionPos) = RegionPos(Math.floorDiv(region.x, BUCKET_SIZE), Math.floorDiv(region.z, BUCKET_SIZE))

    /** 玩家设置 > 0 时优先，否则跟随服务端默认；结果夹到 0..6。 */
    fun effectiveRadius(playerRadius: Int, serverDefault: Int): Int =
        (if (playerRadius > 0) playerRadius else serverDefault).coerceIn(0, MAX_RADIUS)

    /** 切比雪夫半径内的全部区域，从中心由近到远（同圈按欧氏距离，再按 z、x）排序，顺序确定。 */
    fun plan(center: RegionPos, radius: Int): List<RegionPos> {
        val r = radius.coerceIn(0, MAX_RADIUS)
        val out = ArrayList<RegionPos>((2 * r + 1) * (2 * r + 1))
        for (dz in -r..r) for (dx in -r..r) out += RegionPos(center.x + dx, center.z + dz)
        return out.sortedWith(compareBy<RegionPos>(
            { max(abs(it.x - center.x), abs(it.z - center.z)) },
            { (it.x - center.x).toLong().let { d -> d * d } + (it.z - center.z).toLong().let { d -> d * d } },
            { it.z }, { it.x },
        ))
    }

    private val regionKey = Regex("^(-?\\d{1,7})_(-?\\d{1,7})$")

    fun parseKey(key: String): RegionPos? {
        val m = regionKey.matchEntire(key) ?: return null
        if (m.groupValues[1] == "-0" || m.groupValues[2] == "-0") return null
        val x = m.groupValues[1].toInt(); val z = m.groupValues[2].toInt()
        return RegionPos(x, z).takeIf { it.key == key }
    }
}
