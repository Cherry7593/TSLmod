package cn.zenoxs.tslmod.beacon

/** 区块坐标（绝对坐标或相对偏移均可，几何计算只关心相对关系）。 */
data class ChunkCoord(val x: Int, val z: Int)

/**
 * 区块网格线上的一段外边：端点为网格顶点（单位：区块；乘 16 即方块坐标）。
 * 要么 `z1 == z2`（沿 X 的水平边），要么 `x1 == x2`（沿 Z 的边）；且 `x1 <= x2`、`z1 <= z2`。
 */
data class BoundarySegment(val x1: Int, val z1: Int, val x2: Int, val z2: Int) {
    val alongX get() = z1 == z2
    val length get() = (x2 - x1) + (z2 - z1)
}

/** 合并后的外轮廓：水平外边线段（含空洞的内边界）与需要画竖直参考线的拐角顶点。 */
data class BoundaryOutline(val segments: List<BoundarySegment>, val corners: List<ChunkCoord>) {
    val isEmpty get() = segments.isEmpty()
}

/**
 * 选区外轮廓几何：只保留“已选 | 未选”之间的边，消除内部网格线；同一直线上、朝向相同且首尾相接的边合并为一段。
 * 拐角 = 四周 4 个格子里已选数为 1 或 3，或 2 个对角已选（两块只在一点相接）的网格顶点。
 */
object BeaconBoundaryGeometry {
    private enum class Facing { NORTH, SOUTH, WEST, EAST }

    fun outline(cells: Set<ChunkCoord>): BoundaryOutline {
        if (cells.isEmpty()) return BoundaryOutline(emptyList(), emptyList())
        // (直线坐标, 朝向) -> 该直线上单位边的起点
        val runs = HashMap<Pair<Int, Facing>, MutableList<Int>>()
        fun edge(line: Int, facing: Facing, start: Int) = runs.getOrPut(line to facing) { mutableListOf() }.add(start)
        for (c in cells) {
            if (ChunkCoord(c.x, c.z - 1) !in cells) edge(c.z, Facing.NORTH, c.x)
            if (ChunkCoord(c.x, c.z + 1) !in cells) edge(c.z + 1, Facing.SOUTH, c.x)
            if (ChunkCoord(c.x - 1, c.z) !in cells) edge(c.x, Facing.WEST, c.z)
            if (ChunkCoord(c.x + 1, c.z) !in cells) edge(c.x + 1, Facing.EAST, c.z)
        }
        val segments = ArrayList<BoundarySegment>()
        for ((key, starts) in runs) {
            val (line, facing) = key
            starts.sort()
            var runStart = starts[0]
            var runEnd = starts[0] + 1
            fun flush() {
                segments += if (facing == Facing.NORTH || facing == Facing.SOUTH) BoundarySegment(runStart, line, runEnd, line)
                else BoundarySegment(line, runStart, line, runEnd)
            }
            for (i in 1 until starts.size) {
                val s = starts[i]
                if (s == runEnd) runEnd = s + 1 else { flush(); runStart = s; runEnd = s + 1 }
            }
            flush()
        }
        segments.sortWith(compareBy(BoundarySegment::z1, BoundarySegment::x1, BoundarySegment::z2, BoundarySegment::x2))

        val vertices = HashSet<ChunkCoord>()
        for (c in cells) for (dx in 0..1) for (dz in 0..1) vertices += ChunkCoord(c.x + dx, c.z + dz)
        val corners = vertices.filter { v ->
            val nw = ChunkCoord(v.x - 1, v.z - 1) in cells
            val ne = ChunkCoord(v.x, v.z - 1) in cells
            val sw = ChunkCoord(v.x - 1, v.z) in cells
            val se = ChunkCoord(v.x, v.z) in cells
            when (listOf(nw, ne, sw, se).count { it }) {
                1, 3 -> true
                2 -> (nw && se) || (ne && sw)
                else -> false
            }
        }.sortedWith(compareBy(ChunkCoord::z, ChunkCoord::x))
        return BoundaryOutline(segments, corners)
    }

    fun outlineOffsets(offsets: Set<ChunkOffset>, originX: Int = 0, originZ: Int = 0): BoundaryOutline =
        outline(offsets.mapTo(HashSet()) { ChunkCoord(originX + it.dx, originZ + it.dz) })
}
