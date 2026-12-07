package cn.zenoxs.tslmod.beacon

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * 25×25 画布的缩放与平移（纯数学，不依赖渲染）。
 * 平移量 [panX]/[panZ] 以区块为单位：视图中心相对信标区块中心的偏移。
 */
class BeaconViewport {
    var zoom = 1f
        private set
    var panX = 0f
        private set
    var panZ = 0f
        private set

    fun cellSize(width: Int, height: Int) = min(width, height) / GRID.toFloat() * zoom

    /** 偏移 [dx] 所在格子的左边缘屏幕 X（浮点）。 */
    fun cellLeft(dx: Int, left: Int, width: Int, height: Int): Float {
        val cell = cellSize(width, height)
        return left + width / 2f + (dx - 0.5f - panX) * cell
    }

    fun cellTop(dz: Int, top: Int, width: Int, height: Int): Float {
        val cell = cellSize(width, height)
        return top + height / 2f + (dz - 0.5f - panZ) * cell
    }

    /** 屏幕坐标 → 区块偏移（浮点，区块中心为整数）。 */
    fun offsetX(mouseX: Double, left: Int, width: Int, height: Int) = (mouseX - left - width / 2.0) / cellSize(width, height) + panX
    fun offsetZ(mouseY: Double, top: Int, width: Int, height: Int) = (mouseY - top - height / 2.0) / cellSize(width, height) + panZ

    /** 鼠标所在格子；不在 25×25 网格内时返回 null。 */
    fun cellAt(mouseX: Double, mouseY: Double, left: Int, top: Int, width: Int, height: Int): ChunkOffset? {
        if (mouseX < left || mouseY < top || mouseX >= left + width || mouseY >= top + height) return null
        val o = ChunkOffset(floor(offsetX(mouseX, left, width, height) + 0.5).toInt(), floor(offsetZ(mouseY, top, width, height) + 0.5).toInt())
        return o.takeIf { it.within(BeaconUiCodec.GRID_RADIUS) }
    }

    /** 以鼠标位置为锚点缩放，锚点下的地块保持不动。 */
    fun zoomAt(factor: Float, mouseX: Double, mouseY: Double, left: Int, top: Int, width: Int, height: Int) {
        val ax = offsetX(mouseX, left, width, height); val az = offsetZ(mouseY, top, width, height)
        zoom = (zoom * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val cell = cellSize(width, height)
        panX = (ax - (mouseX - left - width / 2.0) / cell).toFloat()
        panZ = (az - (mouseY - top - height / 2.0) / cell).toFloat()
        clamp(width, height)
    }

    fun panByPixels(dx: Double, dy: Double, width: Int, height: Int) {
        val cell = cellSize(width, height)
        panX -= (dx / cell).toFloat(); panZ -= (dy / cell).toFloat()
        clamp(width, height)
    }

    /** 让信标居中，并缩放到恰好看全半径 [radius] 外加一圈留白。 */
    fun fit(radius: Int, width: Int, height: Int) {
        zoom = (GRID / (radius * 2 + 3f)).coerceIn(MIN_ZOOM, MAX_ZOOM)
        panX = 0f; panZ = 0f
        clamp(width, height)
    }

    /** 网格比视口小时居中；否则限制平移不露出网格外的空白。 */
    fun clamp(width: Int, height: Int) {
        val cell = cellSize(width, height)
        if (cell <= 0f) return
        val limitX = max(0f, GRID / 2f - width / (2f * cell))
        val limitZ = max(0f, GRID / 2f - height / (2f * cell))
        panX = panX.coerceIn(-limitX, limitX)
        panZ = panZ.coerceIn(-limitZ, limitZ)
    }

    companion object {
        const val GRID = BeaconUiCodec.GRID_SIZE
        const val MIN_ZOOM = 1f
        const val MAX_ZOOM = 5f
    }
}

/** 与字体无关的排版小工具：调用方注入文字宽度函数。 */
object BeaconText {
    /** 按像素宽度换行（中文逐字、英文按字符）；单个字符超宽时仍独占一行。 */
    fun wrap(text: String, maxWidth: Int, width: (String) -> Int): List<String> {
        if (text.isEmpty()) return listOf("")
        val lines = ArrayList<String>()
        val line = StringBuilder()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val ch = String(Character.toChars(cp))
            if (line.isNotEmpty() && width(line.toString() + ch) > maxWidth) {
                lines += line.toString().trimEnd(); line.setLength(0)
                if (ch == " ") { i += ch.length; continue }
            }
            line.append(ch)
            i += ch.length
        }
        if (line.isNotEmpty()) lines += line.toString()
        return lines
    }

    /**
     * 从左到右流式摆放宽度为 [widths] 的按钮，超出 [maxWidth] 换行；[breakBefore] 中的下标强制另起一组间隔。
     * 返回每个按钮的 (行号, X 偏移)。
     */
    fun flow(widths: List<Int>, maxWidth: Int, gap: Int, groupGap: Int = gap, groupStarts: Set<Int> = emptySet()): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>(widths.size)
        var row = 0
        var x = 0
        widths.forEachIndexed { i, w ->
            val spacing = if (x == 0) 0 else if (i in groupStarts) groupGap else gap
            if (x > 0 && x + spacing + w > maxWidth) { row++; x = 0 }
            val at = if (x == 0) 0 else x + spacing
            out += row to at
            x = at + w
        }
        return out
    }
}
