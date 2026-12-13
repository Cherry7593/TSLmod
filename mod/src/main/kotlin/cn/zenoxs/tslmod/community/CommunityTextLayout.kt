package cn.zenoxs.tslmod.community

/**
 * 按像素宽度排版纯文本：保留原文换行；中日韩字符可在任意字间断行，西文优先在空格处断词，
 * 单个词超宽时按字符硬断。宽度函数按单个码点计量（MC 字体无字距调整，整行宽度即各字宽度之和）。
 */
object CommunityTextLayout {
    fun wrap(text: String, maxWidth: Int, charWidth: (Int) -> Int): List<String> {
        val out = ArrayList<String>()
        for (paragraph in clean(text).split('\n')) wrapParagraph(paragraph, maxWidth.coerceAtLeast(1), charWidth, out)
        return out
    }

    /** 最多保留 [maxLines] 行，第二个值表示是否有被折叠的内容。 */
    fun clamp(lines: List<String>, maxLines: Int): Pair<List<String>, Boolean> =
        if (lines.size <= maxLines) lines to false else lines.take(maxLines) to true

    /** 单行省略：放不下时截到能放下的位置并加 `…`。 */
    fun ellipsize(text: String, maxWidth: Int, charWidth: (Int) -> Int): String {
        val line = clean(text).replace('\n', ' ')
        if (widthOf(line, charWidth) <= maxWidth) return line
        val room = maxWidth - charWidth('…'.code)
        if (room <= 0) return ""
        val sb = StringBuilder()
        var w = 0
        var i = 0
        while (i < line.length) {
            val cp = line.codePointAt(i)
            val cw = charWidth(cp)
            if (w + cw > room) break
            sb.appendCodePoint(cp); w += cw; i += Character.charCount(cp)
        }
        return sb.toString().trimEnd() + "…"
    }

    fun widthOf(text: String, charWidth: (Int) -> Int): Int {
        var w = 0
        text.codePoints().forEach { w += charWidth(it) }
        return w
    }

    /**
     * 去掉 `\r`、制表符换空格、其余控制字符删除（只保留换行）；`§` 换成 `&`，
     * 避免玩家正文被 MC 字体当成格式代码染色，也让逐字量宽与实际绘制一致。
     */
    fun clean(text: String): String = buildString(text.length) {
        for (ch in text) when {
            ch == '\n' -> append('\n')
            ch == '\t' -> append(' ')
            ch == '\u00a7' -> append('&')
            ch == '\r' || Character.isISOControl(ch) -> {}
            else -> append(ch)
        }
    }

    private fun isWide(cp: Int) = cp >= 0x2E80 && Character.UnicodeScript.of(cp) != Character.UnicodeScript.LATIN

    private fun wrapParagraph(text: String, maxWidth: Int, charWidth: (Int) -> Int, out: MutableList<String>) {
        if (text.isEmpty()) { out += ""; return }
        val line = StringBuilder()
        var lineWidth = 0
        // 当前行里最后一个可断点（下标为断点后第一个字符在 line 中的位置），-1 表示没有
        var breakAt = -1
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            val w = charWidth(cp)
            if (lineWidth + w > maxWidth && line.isNotEmpty()) {
                if (cp == ' '.code) {
                    out += line.toString().trimEnd(); line.setLength(0); lineWidth = 0; breakAt = -1
                    continue
                }
                if (breakAt in 1 until line.length && !isWide(cp)) {
                    val rest = line.substring(breakAt)
                    out += line.substring(0, breakAt).trimEnd()
                    line.setLength(0); line.append(rest); lineWidth = widthOf(rest, charWidth)
                } else {
                    out += line.toString().trimEnd(); line.setLength(0); lineWidth = 0
                }
                breakAt = -1
                if (lineWidth + w > maxWidth && line.isNotEmpty()) {
                    out += line.toString(); line.setLength(0); lineWidth = 0
                }
            }
            if (isWide(cp) && line.isNotEmpty()) breakAt = line.length
            line.appendCodePoint(cp)
            lineWidth += w
            if (cp == ' '.code || isWide(cp)) breakAt = line.length
        }
        out += line.toString().trimEnd()
    }
}
