package cn.zenoxs.tslmod.beacon

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class BeaconBoundaryGeometryTest {
    private fun c(x: Int, z: Int) = ChunkCoord(x, z)
    private fun seg(x1: Int, z1: Int, x2: Int, z2: Int) = BoundarySegment(x1, z1, x2, z2)
    private fun rect(x0: Int, z0: Int, x1: Int, z1: Int) = buildSet { for (x in x0..x1) for (z in z0..z1) add(c(x, z)) }
    private fun outline(cells: Set<ChunkCoord>) = BeaconBoundaryGeometry.outline(cells)

    /** 外轮廓总长 = 每个已选格子暴露在外的边数之和（合并不改变总长度）。 */
    private fun exposed(cells: Set<ChunkCoord>) = cells.sumOf { p ->
        listOf(c(p.x + 1, p.z), c(p.x - 1, p.z), c(p.x, p.z + 1), c(p.x, p.z - 1)).count { it !in cells }
    }

    @Test fun `empty selection has no outline`() {
        val o = outline(emptySet())
        assertTrue(o.isEmpty); assertTrue(o.corners.isEmpty())
    }

    @Test fun `single chunk is a square with four corner pillars`() {
        val o = outline(setOf(c(5, 3)))
        assertEquals(setOf(seg(5, 3, 6, 3), seg(5, 4, 6, 4), seg(5, 3, 5, 4), seg(6, 3, 6, 4)), o.segments.toSet())
        assertEquals(listOf(c(5, 3), c(6, 3), c(5, 4), c(6, 4)), o.corners)
    }

    @Test fun `rectangle merges collinear edges and drops interior grid lines`() {
        val cells = rect(0, 0, 3, 1)
        val o = outline(cells)
        assertEquals(setOf(seg(0, 0, 4, 0), seg(0, 2, 4, 2), seg(0, 0, 0, 2), seg(4, 0, 4, 2)), o.segments.toSet())
        assertEquals(setOf(c(0, 0), c(4, 0), c(0, 2), c(4, 2)), o.corners.toSet())
        assertEquals(exposed(cells), o.segments.sumOf { it.length })
        assertTrue(o.segments.none { it.alongX && it.z1 == 1 }, "no interior line")
    }

    @Test fun `L shape has six edges and six corners`() {
        // ■ ■ ■
        // ■
        // ■
        val cells = setOf(c(0, 0), c(1, 0), c(2, 0), c(0, 1), c(0, 2))
        val o = outline(cells)
        assertEquals(setOf(
            seg(0, 0, 3, 0), seg(1, 1, 3, 1), seg(0, 3, 1, 3),
            seg(0, 0, 0, 3), seg(1, 1, 1, 3), seg(3, 0, 3, 1),
        ), o.segments.toSet())
        assertEquals(setOf(c(0, 0), c(3, 0), c(3, 1), c(1, 1), c(1, 3), c(0, 3)), o.corners.toSet())
        assertEquals(exposed(cells), o.segments.sumOf { it.length })
    }

    @Test fun `ring with a hole keeps both outer and inner boundaries`() {
        val cells = rect(-1, -1, 1, 1) - c(0, 0)
        val o = outline(cells)
        assertEquals(setOf(
            seg(-1, -1, 2, -1), seg(-1, 2, 2, 2), seg(-1, -1, -1, 2), seg(2, -1, 2, 2),
            seg(0, 0, 1, 0), seg(0, 1, 1, 1), seg(0, 0, 0, 1), seg(1, 0, 1, 1),
        ), o.segments.toSet())
        assertEquals(setOf(c(-1, -1), c(2, -1), c(-1, 2), c(2, 2), c(0, 0), c(1, 0), c(0, 1), c(1, 1)), o.corners.toSet())
        assertEquals(exposed(cells), o.segments.sumOf { it.length })
    }

    @Test fun `diagonal neighbours touch at a pinch corner without merging across facings`() {
        val o = outline(setOf(c(0, 0), c(1, 1)))
        assertEquals(8, o.segments.size)
        assertTrue(c(1, 1) in o.corners)
        assertEquals(7, o.corners.size)
    }

    @Test fun `big square selection stays compact and deterministic`() {
        val cells = rect(-12, -12, 12, 12)
        val o = outline(cells)
        assertEquals(4, o.segments.size); assertEquals(4, o.corners.size)
        assertEquals(o, outline(cells.shuffled().toSet()))
        assertEquals(BeaconBoundaryGeometry.outlineOffsets(setOf(ChunkOffset(0, 0)), 5, 3), outline(setOf(c(5, 3))))
    }
}
