package cn.zenoxs.tslmod.beacon

import cn.zenoxs.tslmod.beacon.BeaconTerrainCache.Companion.SAMPLES
import cn.zenoxs.tslmod.beacon.BeaconUiCodec.GRID_RADIUS
import cn.zenoxs.tslmod.beacon.BeaconUiCodec.GRID_SIZE
import kotlin.math.roundToInt

/** 每个工作台复用一个 ARGB 缓冲区。切换世界后，即使 revision 相同也不能复用旧图。 */
class BeaconTerrainMap {
    private val pixels = IntArray(SIDE * SIDE)
    private var source: BeaconTerrainCache? = null
    private var revision = -1L
    private var centerX = 0
    private var centerZ = 0

    /** 仅返回需要上传的帧；返回的数组由本对象持有。 */
    fun bake(cache: BeaconTerrainCache, cx: Int, cz: Int): IntArray? {
        if (source === cache && revision == cache.revision && centerX == cx && centerZ == cz) return null

        pixels.fill(UNKNOWN_BG)
        for (z in 0 until GRID_SIZE) for (x in 0 until GRID_SIZE) {
            val chunk = cache.peek(cx + x - GRID_RADIUS, cz + z - GRID_RADIUS) ?: continue
            for (row in 0 until SAMPLES) {
                val start = (z * SAMPLES + row) * SIDE + x * SAMPLES
                for (col in 0 until SAMPLES) {
                    val color = chunk[row * SAMPLES + col]
                    if (color ushr 24 != 0) pixels[start + col] = color
                }
            }
        }
        source = cache
        revision = cache.revision
        centerX = cx
        centerZ = cz
        return pixels
    }

    companion object {
        const val SIDE = GRID_SIZE * SAMPLES
        const val UNKNOWN_BG = 0xFF161B21.toInt()

        /** 先确定 blit 的整数端点，再按相同 UV 比例就近取整各条格线。 */
        fun edges(first: Float, last: Float): IntArray {
            val start = first.roundToInt()
            val span = last.roundToInt() - start
            return IntArray(GRID_SIZE + 1) { start + (it * span + GRID_SIZE / 2) / GRID_SIZE }
        }
    }
}
