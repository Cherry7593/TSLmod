package cn.zenoxs.tslmod.beacon

import kotlin.math.abs
import kotlin.math.max

/** 某个区块在“服务端基线 vs 本地草稿”下的状态。 */
enum class CellState { NONE, SELECTED, ADDED, REMOVED }

/** 一次编辑的结果：是否改动了草稿，以及是否因为上限而少选了区块。 */
data class EditResult(val changed: Boolean, val limited: Boolean) {
    companion object {
        val NOOP = EditResult(changed = false, limited = false)
    }
}

/**
 * 信标选区的本地草稿：先在本地涂抹/框选，最后一次性保存给服务端。
 *
 * - [baseline] 是服务端最后确认的选区；[draft] 是正在编辑的选区；两者不同即 [dirty]。
 * - 撤销/重做以“整笔操作”为单位（一次拖动涂抹、一次框选、一次快捷填充等）。
 * - 所有偏移都限制在 [maxDistance]（切比雪夫距离）内；新增区块不超过 [maxSelected]。
 */
class BeaconSelectionDraft(maxDistance: Int = BeaconUiCodec.GRID_RADIUS, maxSelected: Int = 0, initial: Set<ChunkOffset> = emptySet()) {
    var maxDistance = maxDistance.coerceIn(0, BeaconUiCodec.GRID_RADIUS)
        private set
    var maxSelected = maxSelected.coerceAtLeast(0)
        private set
    var baseline: Set<ChunkOffset> = initial.toSet()
        private set
    private val current = initial.toMutableSet()
    val draft: Set<ChunkOffset> get() = current
    val dirty get() = current != baseline
    val size get() = current.size

    private val undoStack = ArrayDeque<Set<ChunkOffset>>()
    private val redoStack = ArrayDeque<Set<ChunkOffset>>()
    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()

    /** 正在进行的一笔涂抹：开始前的快照；结束时若没有变化则不入栈。 */
    private var strokeStart: Set<ChunkOffset>? = null
    private var strokeErase = false
    private var strokeLimited = false
    private var strokeLast: ChunkOffset? = null
    val stroking get() = strokeStart != null

    fun contains(o: ChunkOffset) = o in current
    fun inRange(o: ChunkOffset) = o.within(maxDistance)

    fun stateOf(o: ChunkOffset): CellState = when {
        o in current && o in baseline -> CellState.SELECTED
        o in current -> CellState.ADDED
        o in baseline -> CellState.REMOVED
        else -> CellState.NONE
    }

    // ---- 涂抹 ----------------------------------------------------------------------------------------

    /** 开始一笔涂抹；[erase] 为 true 时这一笔只擦除。 */
    fun beginStroke(at: ChunkOffset, erase: Boolean): EditResult {
        endStroke()
        strokeStart = current.toSet()
        strokeErase = erase
        strokeLimited = false
        strokeLast = null
        return strokeTo(at)
    }

    /** 拖动到 [to]：沿直线补齐中间格子，快速甩动鼠标也不会漏格。 */
    fun strokeTo(to: ChunkOffset): EditResult {
        if (strokeStart == null) return EditResult.NOOP
        val path = strokeLast?.let { line(it, to) } ?: listOf(to)
        strokeLast = to
        var changed = false
        var limited = false
        for (o in path) {
            if (!inRange(o)) continue
            if (strokeErase) changed = current.remove(o) || changed
            else if (o !in current) {
                if (current.size >= maxSelected) limited = true else { current.add(o); changed = true }
            }
        }
        strokeLimited = strokeLimited || limited
        return EditResult(changed, limited)
    }

    /** 结束当前笔画；返回这一笔整体是否有改动、是否碰到上限。 */
    fun endStroke(): EditResult {
        val start = strokeStart ?: return EditResult.NOOP
        strokeStart = null
        strokeLast = null
        val changed = start != current
        if (changed) record(start)
        return EditResult(changed, strokeLimited)
    }

    // ---- 批量 ----------------------------------------------------------------------------------------

    /** 矩形框选：[erase] 时擦除矩形内区块，否则按离信标由近到远补选直到上限。 */
    fun applyRect(a: ChunkOffset, b: ChunkOffset, erase: Boolean): EditResult {
        endStroke()
        val cells = rect(a, b).filter(::inRange)
        return edit { set ->
            if (erase) { set.removeAll(cells.toSet()); false } else addAll(set, cells)
        }
    }

    /** 快捷半径：把草稿替换为以信标为中心、边长 2r+1 的方形；超出上限时从中心向外截断。 */
    fun fillRadius(radius: Int): EditResult {
        endStroke()
        val r = radius.coerceIn(0, maxDistance)
        return edit { set -> set.clear(); addAll(set, rect(ChunkOffset(-r, -r), ChunkOffset(r, r))) }
    }

    fun clear(): EditResult { endStroke(); return edit { it.clear(); false } }

    /** 重置到服务端基线（可撤销）。 */
    fun reset(): EditResult { endStroke(); return edit { it.clear(); it.addAll(baseline); false } }

    fun undo(): Boolean {
        endStroke()
        val previous = undoStack.removeLastOrNull() ?: return false
        redoStack.addLast(current.toSet())
        current.clear(); current.addAll(previous)
        return true
    }

    fun redo(): Boolean {
        endStroke()
        val next = redoStack.removeLastOrNull() ?: return false
        undoStack.addLast(current.toSet())
        current.clear(); current.addAll(next)
        return true
    }

    // ---- 服务端快照合并 --------------------------------------------------------------------------------

    /**
     * 合并服务端快照：
     * - [open] 为 true（新打开）：整体重置为服务端选区，清空历史；
     * - 信标未绑定：清空草稿与历史；
     * - 服务端选区与上次基线一致（例如只是装卸核心）：保留正在画的草稿；
     * - 服务端选区已变化（例如刚保存成功）：同步基线、草稿与历史清空。
     */
    fun applyServer(offsets: Set<ChunkOffset>, maxDistance: Int, maxSelected: Int, bound: Boolean, open: Boolean) {
        this.maxDistance = maxDistance.coerceIn(0, BeaconUiCodec.GRID_RADIUS)
        this.maxSelected = maxSelected.coerceAtLeast(0)
        val keepDraft = !open && bound && offsets == baseline
        baseline = offsets.toSet()
        if (keepDraft) {
            // 上限或距离收紧时，草稿与撤销/重做历史都裁到新限制内（近者优先），保证仍可保存。
            val fitted = trimmed(current)
            if (fitted.size != current.size) { current.clear(); current.addAll(fitted) }
            for (stack in listOf(undoStack, redoStack)) {
                val kept = stack.map(::trimmed)
                stack.clear(); stack.addAll(kept)
            }
            return
        }
        strokeStart = null
        strokeLast = null
        current.clear(); current.addAll(baseline)
        undoStack.clear(); redoStack.clear()
    }

    private fun trimmed(set: Set<ChunkOffset>): Set<ChunkOffset> {
        val inside = set.filter(::inRange)
        return if (inside.size <= maxSelected) inside.toSet() else inside.sortedWith(nearFirst).take(maxSelected).toSet()
    }

    private fun addAll(set: MutableSet<ChunkOffset>, cells: List<ChunkOffset>): Boolean {
        var limited = false
        for (o in cells.sortedWith(nearFirst)) {
            if (o in set) continue
            if (set.size >= maxSelected) { limited = true; break }
            set.add(o)
        }
        return limited
    }

    private inline fun edit(block: (MutableSet<ChunkOffset>) -> Boolean): EditResult {
        val before = current.toSet()
        val limited = block(current)
        val changed = before != current
        if (changed) record(before)
        return EditResult(changed, limited)
    }

    private fun record(before: Set<ChunkOffset>) {
        undoStack.addLast(before)
        while (undoStack.size > HISTORY) undoStack.removeFirst()
        redoStack.clear()
    }

    companion object {
        const val HISTORY = 64

        /** 离信标由近到远（切比雪夫距离，再按欧氏距离与坐标稳定排序）。 */
        val nearFirst: Comparator<ChunkOffset> = compareBy<ChunkOffset>({ max(abs(it.dx), abs(it.dz)) }, { it.dx * it.dx + it.dz * it.dz }, { it.dz }, { it.dx })

        /** 闭区间矩形内的全部偏移。 */
        fun rect(a: ChunkOffset, b: ChunkOffset): List<ChunkOffset> {
            val x0 = minOf(a.dx, b.dx); val x1 = maxOf(a.dx, b.dx)
            val z0 = minOf(a.dz, b.dz); val z1 = maxOf(a.dz, b.dz)
            return buildList { for (z in z0..z1) for (x in x0..x1) add(ChunkOffset(x, z)) }
        }

        /** Bresenham 直线（含两端），用于拖动补格。 */
        fun line(a: ChunkOffset, b: ChunkOffset): List<ChunkOffset> = buildList {
            var x = a.dx; var z = a.dz
            val dx = abs(b.dx - x); val dz = -abs(b.dz - z)
            val sx = if (x < b.dx) 1 else -1; val sz = if (z < b.dz) 1 else -1
            var err = dx + dz
            while (true) {
                add(ChunkOffset(x, z))
                if (x == b.dx && z == b.dz) break
                val e2 = 2 * err
                if (e2 >= dz) { err += dz; x += sx }
                if (e2 <= dx) { err += dx; z += sz }
            }
        }
    }
}
