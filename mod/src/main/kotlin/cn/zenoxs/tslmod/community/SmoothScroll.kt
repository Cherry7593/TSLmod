package cn.zenoxs.tslmod.community

import kotlin.math.abs
import kotlin.math.exp

/**
 * 平滑滚动：滚轮只改目标值（连续滚动累加），显示值每帧按经过的时间指数逼近目标，约 120ms 到位。
 * 目标与显示值始终夹在 `0..max` 内，到顶到底不越界、不回弹；拖动或内容变短时可 [jumpTo] 立即到位。
 * 「滚到底自动加载」等判断应基于 [target]，平滑过程中不会重复触发。只在渲染线程上使用。
 */
class SmoothScroll(private val timeConstantMs: Double = 25.0) {
    var target = 0.0
        private set
    var current = 0.0
        private set
    var max = 0.0
        private set
    private var lastMs = -1L

    /** 显示用的整数位置。 */
    val offset get() = current.toInt()

    fun setMax(value: Double) {
        max = value.coerceAtLeast(0.0)
        target = target.coerceIn(0.0, max)
        current = current.coerceIn(0.0, max)
    }

    /** 滚轮：正数往下。 */
    fun scrollBy(delta: Double) {
        target = (target + delta).coerceIn(0.0, max)
    }

    fun jumpTo(value: Double) {
        target = value.coerceIn(0.0, max)
        current = target
    }

    /** 每帧调用一次；返回是否仍在移动。 */
    fun update(nowMs: Long): Boolean {
        val dt = if (lastMs < 0) 0L else (nowMs - lastMs).coerceIn(0L, 250L)
        lastMs = nowMs
        val diff = target - current
        if (abs(diff) < SNAP) { current = target; return false }
        current += diff * (1 - exp(-dt / timeConstantMs))
        if (abs(target - current) < SNAP) current = target
        current = current.coerceIn(0.0, max)
        return current != target
    }

    /** 目标已接近底部（[margin] 以内）：用于自动加载下一页。 */
    fun nearEnd(margin: Double) = target >= max - margin

    companion object {
        /** 每格滚轮约三行正文（行高 10 加卡片间距）。 */
        const val WHEEL_STEP = 45.0
        private const val SNAP = 0.5
    }
}
