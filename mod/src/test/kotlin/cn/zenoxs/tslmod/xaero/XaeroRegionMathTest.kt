package cn.zenoxs.tslmod.xaero

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class XaeroRegionMathTest {
    @Test
    fun `block to region uses arithmetic shift`() {
        assertEquals(0, XaeroRegionMath.regionOf(0))
        assertEquals(0, XaeroRegionMath.regionOf(511))
        assertEquals(1, XaeroRegionMath.regionOf(512))
        assertEquals(-1, XaeroRegionMath.regionOf(-1))
        assertEquals(-1, XaeroRegionMath.regionOf(-512))
        assertEquals(-2, XaeroRegionMath.regionOf(-513))
        assertEquals(RegionPos(107, -3), XaeroRegionMath.regionOf(107 * 512 + 5, -1100))
    }

    @Test
    fun `region to bucket uses floor division`() {
        assertEquals(RegionPos(6, 6), XaeroRegionMath.bucketOf(RegionPos(107, 107)))
        assertEquals(RegionPos(0, 0), XaeroRegionMath.bucketOf(RegionPos(15, 0)))
        assertEquals(RegionPos(1, -1), XaeroRegionMath.bucketOf(RegionPos(16, -1)))
        assertEquals(RegionPos(-1, -2), XaeroRegionMath.bucketOf(RegionPos(-16, -17)))
    }

    @Test
    fun `effective radius prefers player then server and clamps`() {
        assertEquals(2, XaeroRegionMath.effectiveRadius(0, 2))
        assertEquals(4, XaeroRegionMath.effectiveRadius(4, 2))
        assertEquals(6, XaeroRegionMath.effectiveRadius(9, 2))
        assertEquals(6, XaeroRegionMath.effectiveRadius(0, 50))
        assertEquals(0, XaeroRegionMath.effectiveRadius(-3, -1))
    }

    @Test
    fun `5x5 plan is ordered from center outwards`() {
        val center = RegionPos(-1, 3)
        val plan = XaeroRegionMath.plan(center, 2)
        assertEquals(25, plan.size)
        assertEquals(25, plan.toSet().size)
        assertEquals(center, plan.first())
        // 第一圈 8 个，先十字（欧氏距离 1）后对角
        val ring1 = plan.subList(1, 9)
        assertEquals(setOf(RegionPos(-1, 2), RegionPos(-2, 3), RegionPos(0, 3), RegionPos(-1, 4)), ring1.take(4).toSet())
        assertEquals(setOf(RegionPos(-2, 2), RegionPos(0, 2), RegionPos(-2, 4), RegionPos(0, 4)), ring1.drop(4).toSet())
        val distances = plan.map { maxOf(kotlin.math.abs(it.x - center.x), kotlin.math.abs(it.z - center.z)) }
        assertEquals(distances.sorted(), distances)
        assertEquals(List(9) { 1 } .size, plan.count { maxOf(kotlin.math.abs(it.x - center.x), kotlin.math.abs(it.z - center.z)) <= 1 })
        assertEquals(plan, XaeroRegionMath.plan(center, 2)) // 顺序确定
    }

    @Test
    fun `plan radius is capped at six`() {
        assertEquals(1, XaeroRegionMath.plan(RegionPos(0, 0), 0).size)
        assertEquals(169, XaeroRegionMath.plan(RegionPos(0, 0), 6).size)
        assertEquals(169, XaeroRegionMath.plan(RegionPos(0, 0), 100).size)
    }

    @Test
    fun `region keys parse strictly`() {
        assertEquals(RegionPos(107, -3), XaeroRegionMath.parseKey("107_-3"))
        assertEquals(RegionPos(0, 0), XaeroRegionMath.parseKey("0_0"))
        for (bad in listOf("", "1_", "_1", "1-2", "01_2", "-0_1", "1_2_3", "a_b", "1 _2", "12345678_0", "+1_2")) {
            assertNull(XaeroRegionMath.parseKey(bad), bad)
        }
    }
}
