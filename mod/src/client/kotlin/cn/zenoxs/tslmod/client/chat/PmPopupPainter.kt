package cn.zenoxs.tslmod.client.chat

import cn.zenoxs.tslmod.client.TslModClient
import cn.zenoxs.tslmod.chat.ChatTabLayout
import cn.zenoxs.tslmod.chat.PmPopup
import cn.zenoxs.tslmod.chat.ChatState

/** 使用与命中测试相同的 Frame；无输入监听，不更改浏览视图或未读状态。 */
internal object PmPopupPainter {
    private val text = 0xFFF3F3F3.toInt()
    private val dim = 0xFFA7A7AD.toInt()
    private val pink = 0xFFFF9DE9.toInt()
    private val edge = 0xFF707077.toInt()
    private val background = 0xEA15151A.toInt()

    fun draw(c: ChatTabCanvas, f: PmPopup.Frame, state: ChatState, mouseX: Int, mouseY: Int) {
        val right = f.x + f.width
        val picker = f.mode == PmPopup.Mode.PICKER
        c.fill(f.x, f.top, right, f.top + 1, edge)
        c.fill(f.x, f.bottom - 1, right, f.bottom, edge)
        c.fill(f.x, f.top + 1, f.x + 1, f.bottom - 1, edge)
        c.fill(right - 1, f.top + 1, right, f.bottom - 1, edge)
        c.fill(f.x + 1, f.top + 1, right - 1, f.bottom - 1, background)
        if (f.width < 3) return
        fun hovered(y: Int) = mouseX in f.x + 1 until right - 1 && mouseY in y until y + PmPopup.ROW
        fun highlight(y: Int, selected: Boolean = false) {
            if (selected || hovered(y)) c.fill(f.x + 1, y, right - 1, y + PmPopup.ROW,
                if (hovered(y)) 0x405F5F69 else 0x406C4165)
            if (selected) c.fill(f.x + 1, y, f.x + 2, y + PmPopup.ROW, pink)
        }
        fun label(s: String, x: Int, y: Int, color: Int, end: Int = right - 4) {
            val room = end - x
            if (room <= 0) return
            val value = if (c.font.width(s) <= room) s else {
                val remaining = room - c.font.width("…")
                if (remaining < 0) return
                c.font.plainSubstrByWidth(s, remaining) + "…"
            }
            c.text(value, x, y + 3, color)
        }
        val header = f.top + 1
        if (!picker) highlight(header, state.selected == "pm")
        if (!picker) label("全部私聊", f.x + 5, header, text) // Picker header is a native editable search box.
        c.fill(f.x + 1, f.bodyY - 1, right - 1, f.bodyY, 0x50707077)
        if (f.bodyY < f.footerY) f.emptyText?.let { label(it, f.x + 5, f.bodyY, dim) }
        f.names.forEachIndexed { i, name ->
            val y = f.bodyY + i * PmPopup.ROW
            val id = "pm:$name"
            highlight(y, state.selected.equals(id, ignoreCase = true))
            val online = if (picker) true else state.isOnline(name)
            if (f.width >= 18) {
                val x = f.x + 5
                when (online) {
                    true -> c.fill(x, y + 5, x + 4, y + 9, 0xFF80D79A.toInt())
                    false -> c.fill(x, y + 7, x + 4, y + 8, dim)
                    null -> { c.fill(x, y + 5, x + 4, y + 9, dim); c.fill(x + 1, y + 6, x + 3, y + 8, background) }
                }
            }
            var end = right - 4
            if (!picker && hovered(y)) {
                end = f.closeX
                if (f.closeX >= f.x + 1) label("×", f.closeX + 3, y, if (mouseX >= f.closeX) pink else text)
            }
            if (!picker && TslModClient.config.chat.showPmUnreadBadge) {
                ChatTabLayout.badgeText(state.unread(id))?.let { badge ->
                    val left = end - c.font.width(badge) - 4
                    if (left > f.x + 14) {
                        c.fill(left, y + 2, end, y + 12, 0xFFAE3937.toInt())
                        c.text(badge, left + 2, y + 3, text)
                        end = left - 2
                    }
                }
            }
            label(name, f.x + 13, y, if (online == false) dim else text, end)
        }
        if (f.maxOffset > 0 && f.names.isNotEmpty()) {
            val track = f.footerY - f.bodyY
            val length = (track * f.names.size / (f.names.size + f.maxOffset)).coerceAtLeast(2)
            val top = f.bodyY + (track - length) * f.offset / f.maxOffset
            c.fill(right - 1, top, right, top + length, pink)
        }
        highlight(f.footerY)
        c.fill(f.x + 1, f.footerY, right - 1, f.footerY + 1, 0x50707077)
        label(if (picker) "‹ 返回联系人" else "+ 发起新私聊", f.x + 5, f.footerY, pink)
    }
}
