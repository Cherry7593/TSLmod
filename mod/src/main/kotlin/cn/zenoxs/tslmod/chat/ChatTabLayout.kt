package cn.zenoxs.tslmod.chat

/**
 * 聊天页签行的纯布局与配色计算，不引用 Minecraft 类，方便单测。坐标都是 GUI 缩放后的像素。
 *
 * 原版聊天界面（四个版本一致）：输入框底色占 `[H-14, H-2)`，打开聊天时消息最底一行贴着 `H-40`。
 * 页签行放在两者之间的空档 `[H-27, H-15)`，再在 `H-15` 画一条 1 像素的发送目标色线贴住输入框，
 * 不压原版消息。命令用法提示也画在这一行，所以命令模式下整行隐藏（见 ChatTabUi）。
 */
object ChatTabLayout {
    const val ROW_HEIGHT = 12
    /** 页签行底边到屏幕底边的距离；输入框底色从 `H-14` 开始，中间留 1 像素给目标色线。 */
    const val ROW_BOTTOM_OFFSET = 15
    const val EDGE = 2
    const val PAD = 4
    const val GAP = 2
    const val BADGE_GAP = 3
    /** 收缩时标签文字最少保留的像素（大约两个汉字）。 */
    const val MIN_LABEL = 18
    const val ARROW_WIDTH = 11
    /** 页签区与右侧“发往”提示之间至少留的空。 */
    const val CHIP_GAP = 6
    const val SETTINGS_ROW = 15
    const val SETTINGS_WIDTH = 138
    /** 设置行左右内边距（标签从 left+5 画起，“开/关”右对齐到 right-5）。 */
    const val SETTINGS_INSET = 5
    /** 标签与右侧“开/关”之间至少留的空。 */
    const val SETTINGS_STATUS_GAP = 12

    /**
     * [labelWidth] / [statusWidth] 是最宽标签与最宽状态文字的像素宽；放不下时面板向左加宽（不超出屏幕），
     * 保证“左下栏跟随当前频道”这类长标签不压到开关状态。
     */
    class SettingsPanel(width: Int, height: Int, private val count: Int, labelWidth: Int = 0, statusWidth: Int = 0) {
        val right = width - EDGE
        val left = maxOf(EDGE, right - maxOf(SETTINGS_WIDTH, SETTINGS_INSET * 2 + labelWidth + SETTINGS_STATUS_GAP + statusWidth))
        val bottom = rowTop(height) - 2
        val top = bottom - (count + 1) * SETTINGS_ROW - 2
        fun contains(x: Double, y: Double) = x >= left && x < right && y >= top && y < bottom
        fun switchY(index: Int) = top + 1 + (index + 1) * SETTINGS_ROW
        fun rowAt(x: Double, y: Double): Int? {
            val start = switchY(0)
            if (!contains(x, y) || y < start) return null
            return ((y.toInt() - start) / SETTINGS_ROW).takeIf { it in 0 until count }
        }
    }

    const val GEAR_WIDTH = 15
    fun gearX(screenWidth: Int) = screenWidth - EDGE - GEAR_WIDTH

    fun rowTop(screenHeight: Int): Int = screenHeight - ROW_BOTTOM_OFFSET - ROW_HEIGHT
    fun accentY(screenHeight: Int): Int = screenHeight - ROW_BOTTOM_OFFSET

    /** 一个页签的测量结果：标签文字宽度、未读徽标宽度（0 表示不显示）。 */
    data class TabSize(val labelWidth: Int, val badgeWidth: Int = 0, val mentionWidth: Int = 0) {
        val marksWidth get() = (if (badgeWidth > 0) BADGE_GAP + badgeWidth else 0) +
            (if (mentionWidth > 0) BADGE_GAP + mentionWidth else 0)
    }

    /** 摆好的页签：[labelWidth] 是标签文字可用的最大宽度，超出时由绘制方截断加省略号。 */
    data class Placed(val index: Int, val x: Int, val width: Int, val labelWidth: Int)

    /** 一行的摆放结果；放不下时只显示包含选中页签的连续一段，两侧用箭头表示还有隐藏的页签。 */
    data class Row(
        val tabs: List<Placed>,
        val prevArrowX: Int? = null,
        val nextArrowX: Int? = null,
    ) {
        val firstShown: Int get() = tabs.firstOrNull()?.index ?: 0
        val lastShown: Int get() = tabs.lastOrNull()?.index ?: -1
    }

    sealed interface Hit {
        data class Tab(val index: Int) : Hit
        data object Prev : Hit
        data object Next : Hit
    }

    private fun width(t: TabSize, labelCap: Int): Int =
        PAD + minOf(t.labelWidth, labelCap) + t.marksWidth + PAD

    private fun span(tabs: List<TabSize>, from: Int, to: Int, labelCap: Int): Int =
        (from..to).sumOf { width(tabs[it], labelCap) } + GAP * (to - from)

    /**
     * 从 [x0] 开始在 [maxWidth] 内摆放页签：先原样摆；放不下就把所有标签统一截短（最少 [MIN_LABEL]）；
     * 还放不下就以 [selected] 为中心向两侧扩展可见区间，并给隐藏的一侧留出箭头位。
     */
    fun arrange(tabs: List<TabSize>, selected: Int, x0: Int, maxWidth: Int): Row {
        if (tabs.isEmpty() || maxWidth <= 0) return Row(emptyList())
        val last = tabs.lastIndex
        val longest = tabs.maxOf { it.labelWidth }
        if (span(tabs, 0, last, longest) <= maxWidth) return place(tabs, 0, last, longest, x0, false)

        // 二分截断宽度，服务端标签再长也不会按像素逐个尝试。
        var loCap = MIN_LABEL
        var hiCap = longest.coerceAtLeast(loCap)
        while (loCap < hiCap) {
            val mid = loCap + (hiCap - loCap + 1) / 2
            if (span(tabs, 0, last, mid) <= maxWidth) loCap = mid else hiCap = mid - 1
        }
        val cap = loCap
        if (span(tabs, 0, last, cap) <= maxWidth) return place(tabs, 0, last, cap, x0, false)
        val sel = selected.coerceIn(0, last)
        fun need(lo: Int, hi: Int): Int =
            span(tabs, lo, hi, cap) + (if (lo > 0) ARROW_WIDTH + GAP else 0) + (if (hi < last) ARROW_WIDTH + GAP else 0)
        var lo = sel
        var hi = sel
        var grew = true
        while (grew) {
            grew = false
            if (hi < last && need(lo, hi + 1) <= maxWidth) { hi++; grew = true }
            if (lo > 0 && need(lo - 1, hi) <= maxWidth) { lo--; grew = true }
        }
        val row = place(tabs, lo, hi, cap, x0, true)
        if (lo == hi && need(lo, hi) > maxWidth) {
            // 连选中页签都放不下（极窄窗口）：再压缩它的标签，最少留 0。
            val p = row.tabs.single()
            val over = need(lo, hi) - maxWidth
            if (over > p.labelWidth) return Row(emptyList()) // 固定按钮优先；连徽标和箭头都放不下。
            val label = p.labelWidth - over
            val shrunk = p.copy(width = p.width - (p.labelWidth - label), labelWidth = label)
            val next = row.nextArrowX?.let { shrunk.x + shrunk.width + GAP }
            return row.copy(tabs = listOf(shrunk), nextArrowX = next)
        }
        return row
    }

    private fun place(tabs: List<TabSize>, lo: Int, hi: Int, cap: Int, x0: Int, arrows: Boolean): Row {
        var x = x0
        val prev = if (arrows && lo > 0) x.also { x += ARROW_WIDTH + GAP } else null
        val placed = (lo..hi).map { i ->
            val w = width(tabs[i], cap)
            Placed(i, x, w, minOf(tabs[i].labelWidth, cap)).also { x += w + GAP }
        }
        val next = if (arrows && hi < tabs.lastIndex) x else null
        return Row(placed, prev, next)
    }

    /** 命中测试；只认页签行内的点。 */
    fun hit(row: Row, top: Int, x: Double, y: Double): Hit? {
        if (y < top || y >= top + ROW_HEIGHT) return null
        row.prevArrowX?.let { if (x >= it && x < it + ARROW_WIDTH) return Hit.Prev }
        row.nextArrowX?.let { if (x >= it && x < it + ARROW_WIDTH) return Hit.Next }
        return row.tabs.firstOrNull { x >= it.x && x < it.x + it.width }?.let { Hit.Tab(it.index) }
    }

    /** 未读徽标文字；0 或负数不显示。 */
    fun badgeText(unread: Int): String? = when {
        unread <= 0 -> null
        unread > 99 -> "99+"
        else -> unread.toString()
    }

    /** 循环切换：从 [current] 前进 [step] 步；current 不在范围内时从第一个开始。 */
    fun cycle(current: Int, step: Int, size: Int): Int {
        if (size <= 0) return -1
        if (current !in 0 until size) return if (step < 0) size - 1 else 0
        return Math.floorMod(current + step, size)
    }

    private val legacy = intArrayOf(
        0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
        0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF,
    )
    private val named = listOf(
        "black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple", "gold", "gray",
        "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow", "white",
    )

    /**
     * 解析频道颜色，返回不透明 ARGB；认不出返回 null。
     * 支持 `#RRGGBB` / `RRGGBB` / `0xRRGGBB` / `#RGB`、旧式颜色码 `&a` / `§a` / `a`、以及原版颜色名（`green`、`GOLD`、`grey`）。
     */
    fun parseColor(raw: String?): Int? {
        val s = raw?.trim()?.lowercase() ?: return null
        if (s.isEmpty()) return null
        val code = s.removePrefix("&").removePrefix("§")
        if (code.length == 1) return code[0].digitToIntOrNull(16)?.let { legacy[it] or OPAQUE }
        val idx = named.indexOf(s.replace(' ', '_').replace("grey", "gray"))
        if (idx >= 0) return legacy[idx] or OPAQUE
        val hex = s.removePrefix("#").removePrefix("0x")
        val rgb = when (hex.length) {
            6 -> hex.toIntOrNull(16)
            3 -> hex.toIntOrNull(16)?.let { ((it shr 8 and 0xF) * 0x110000) or ((it shr 4 and 0xF) * 0x1100) or ((it and 0xF) * 0x11) }
            else -> null
        } ?: return null
        return rgb or OPAQUE
    }

    /** 太暗的颜色（如 black / dark_blue）在半透明黑底上看不清：按亮度向白色混合，保证可读。 */
    fun readable(argb: Int): Int {
        val r = argb shr 16 and 0xFF
        val g = argb shr 8 and 0xFF
        val b = argb and 0xFF
        val luma = (r * 299 + g * 587 + b * 114) / 1000
        if (luma >= 110) return argb or OPAQUE
        val t = (110 - luma) / 110.0 * 0.6
        fun mix(c: Int) = (c + (255 - c) * t).toInt().coerceIn(0, 255)
        return OPAQUE or (mix(r) shl 16) or (mix(g) shl 8) or mix(b)
    }

    fun withAlpha(argb: Int, alpha: Int): Int = (alpha.coerceIn(0, 255) shl 24) or (argb and 0xFFFFFF)

    /** `0xFF000000`。 */
    const val OPAQUE = -0x1000000
}
