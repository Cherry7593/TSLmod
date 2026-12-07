package cn.zenoxs.tslmod.beacon

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class BeaconSelectionDraftTest {
    private fun o(dx: Int, dz: Int) = ChunkOffset(dx, dz)
    private fun draft(max: Int = 256, distance: Int = 12, initial: Set<ChunkOffset> = emptySet()) = BeaconSelectionDraft(distance, max, initial)

    @Test fun `brush stroke paints a continuous line and counts as one undo step`() {
        val d = draft()
        assertTrue(d.beginStroke(o(0, 0), erase = false).changed)
        d.strokeTo(o(4, 2)) // 快速甩动：中间格子由直线补齐
        assertEquals(BeaconSelectionDraft.line(o(0, 0), o(4, 2)).toSet(), d.draft)
        assertTrue(d.endStroke().changed)
        assertTrue(d.dirty); assertTrue(d.canUndo)
        assertTrue(d.undo()); assertTrue(d.draft.isEmpty()); assertFalse(d.dirty)
        assertTrue(d.redo()); assertEquals(5, d.size)
    }

    @Test fun `erase stroke removes cells and an unchanged stroke leaves no history`() {
        val d = draft(initial = setOf(o(0, 0), o(1, 0), o(2, 0)))
        d.beginStroke(o(0, 0), erase = true); d.strokeTo(o(1, 0)); d.endStroke()
        assertEquals(setOf(o(2, 0)), d.draft)
        assertEquals(CellState.REMOVED, d.stateOf(o(0, 0))); assertEquals(CellState.SELECTED, d.stateOf(o(2, 0)))
        d.undo(); assertFalse(d.canUndo)
        d.beginStroke(o(5, 5), erase = true); assertFalse(d.endStroke().changed); assertFalse(d.canUndo)
        d.beginStroke(o(5, 5), erase = false); d.endStroke()
        assertEquals(CellState.ADDED, d.stateOf(o(5, 5))); assertEquals(CellState.NONE, d.stateOf(o(6, 6)))
    }

    @Test fun `rectangle selection adds or erases within distance`() {
        val d = draft(distance = 2)
        assertTrue(d.applyRect(o(-3, -3), o(1, 1), erase = false).changed)
        assertEquals(BeaconSelectionDraft.rect(o(-2, -2), o(1, 1)).toSet(), d.draft) // 超出半径的格子被忽略
        d.applyRect(o(0, 0), o(1, 1), erase = true)
        assertEquals(12, d.size); assertFalse(d.contains(o(1, 1)))
        assertFalse(d.inRange(o(3, 0))); assertTrue(d.inRange(o(-2, 2)))
        d.beginStroke(o(3, 0), erase = false); assertFalse(d.endStroke().changed)
    }

    @Test fun `quick radius replaces the draft and truncates from the centre at the limit`() {
        val d = draft(max = 20, initial = setOf(o(10, 10)))
        assertFalse(d.fillRadius(1).limited); assertEquals(BeaconSelectionDraft.rect(o(-1, -1), o(1, 1)).toSet(), d.draft)
        val r = d.fillRadius(4)
        assertTrue(r.limited); assertEquals(20, d.size)
        assertTrue(BeaconSelectionDraft.rect(o(-1, -1), o(1, 1)).all(d::contains), "inner 3×3 kept before the outer ring")
        assertTrue(d.draft.all { it.within(2) })
        d.clear(); assertEquals(0, d.size); d.undo(); assertEquals(20, d.size)
        val small = draft(distance = 1, max = 100)
        small.fillRadius(4); assertEquals(9, small.size) // 半径被服务端距离限制
    }

    @Test fun `painting stops at the selection limit and reports it`() {
        val d = draft(max = 3)
        d.beginStroke(o(0, 0), erase = false)
        val r = d.strokeTo(o(5, 0))
        assertTrue(r.limited); assertEquals(3, d.size)
        assertTrue(d.endStroke().limited)
        assertTrue(d.applyRect(o(0, 1), o(2, 2), erase = false).limited)
        val none = draft(max = 0)
        assertTrue(none.beginStroke(o(0, 0), erase = false).limited); assertEquals(0, none.size)
    }

    @Test fun `history is capped and new edits clear redo`() {
        val d = draft()
        repeat(BeaconSelectionDraft.HISTORY + 10) { i -> d.beginStroke(o(i % 25 - 12, i / 25 - 12), erase = false); d.endStroke() }
        var undos = 0
        while (d.undo()) undos++
        assertEquals(BeaconSelectionDraft.HISTORY, undos)
        d.redo(); assertTrue(d.canRedo)
        d.beginStroke(o(12, 12), erase = false); d.endStroke()
        assertFalse(d.canRedo)
        assertFalse(draft().undo()); assertFalse(draft().redo())
    }

    @Test fun `reset returns to the server baseline and is undoable`() {
        val base = setOf(o(0, 0))
        val d = draft(initial = base)
        d.fillRadius(1); assertTrue(d.dirty)
        assertTrue(d.reset().changed); assertEquals(base, d.draft); assertFalse(d.dirty)
        d.undo(); assertEquals(9, d.size)
        assertFalse(draft(initial = base).reset().changed)
    }

    @Test fun `server snapshot keeps the draft when only cores changed`() {
        val base = setOf(o(0, 0), o(1, 0))
        val d = draft(initial = base)
        d.beginStroke(o(0, 1), erase = false); d.endStroke()
        d.applyServer(base, 12, 256, bound = true, open = false) // 只是装卸核心
        assertTrue(d.dirty); assertTrue(d.contains(o(0, 1))); assertTrue(d.canUndo)
    }

    @Test fun `server snapshot with a new selection syncs baseline and clears dirty`() {
        val d = draft(initial = setOf(o(0, 0)))
        d.beginStroke(o(0, 1), erase = false); d.endStroke()
        val saved = setOf(o(0, 0), o(0, 1))
        d.applyServer(saved, 12, 256, bound = true, open = false)
        assertFalse(d.dirty); assertEquals(saved, d.baseline); assertFalse(d.canUndo)
        val other = setOf(o(3, 3))
        d.beginStroke(o(5, 5), erase = false); d.endStroke()
        d.applyServer(other, 12, 256, bound = true, open = false) // 服务端从别处改了选区：以服务端为准
        assertEquals(other, d.draft); assertFalse(d.dirty)
    }

    @Test fun `unbinding or reopening drops the draft`() {
        val base = setOf(o(0, 0))
        val d = draft(initial = base)
        d.fillRadius(2)
        d.applyServer(base, 12, 256, bound = false, open = false)
        assertEquals(base, d.draft); assertFalse(d.dirty); assertFalse(d.canUndo)
        d.fillRadius(2)
        d.applyServer(base, 12, 256, bound = true, open = true)
        assertEquals(base, d.draft); assertFalse(d.dirty)
    }

    @Test fun `tightened distance trims kept draft cells`() {
        val base = setOf(o(0, 0))
        val d = draft(initial = base)
        d.applyRect(o(-5, 0), o(5, 0), erase = false)
        d.applyServer(base, 2, 256, bound = true, open = false)
        assertTrue(d.draft.all { it.within(2) }); assertEquals(5, d.size)
        assertTrue(d.dirty)
    }

    @Test fun `tightened selection limit trims the kept draft and its history nearest first`() {
        val base = setOf(o(0, 0))
        val d = draft(initial = base)
        d.applyRect(o(-3, 0), o(3, 0), erase = false) // 7 格
        d.beginStroke(o(0, 5), erase = false); d.endStroke() // 8 格
        d.applyServer(base, 12, 3, bound = true, open = false)
        assertEquals(setOf(o(-1, 0), o(0, 0), o(1, 0)), d.draft)
        assertTrue(d.undo()) // 历史里的快照同样被裁剪，撤销不会恢复超限格子
        assertTrue(d.size <= 3)
        while (d.undo()) assertTrue(d.size <= 3)
        while (d.redo()) assertTrue(d.size <= 3)
    }

    @Test fun `bresenham line and rectangle helpers`() {
        assertEquals(listOf(o(0, 0), o(1, 1), o(2, 2)), BeaconSelectionDraft.line(o(0, 0), o(2, 2)))
        assertEquals(listOf(o(3, 0), o(2, 0), o(1, 0)), BeaconSelectionDraft.line(o(3, 0), o(1, 0)))
        assertEquals(listOf(o(0, 0)), BeaconSelectionDraft.line(o(0, 0), o(0, 0)))
        val steep = BeaconSelectionDraft.line(o(0, 0), o(1, 5))
        assertEquals(6, steep.size); assertEquals(o(1, 5), steep.last())
        steep.zipWithNext().forEach { (a, b) -> assertTrue(kotlin.math.abs(a.dx - b.dx) <= 1 && kotlin.math.abs(a.dz - b.dz) <= 1) }
        assertEquals(6, BeaconSelectionDraft.rect(o(2, 1), o(0, 0)).size)
    }
}
