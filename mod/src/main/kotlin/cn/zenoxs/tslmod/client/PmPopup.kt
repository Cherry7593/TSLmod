package cn.zenoxs.tslmod.client

/** 一个聊天界面持有一个实例；浮层本身不读写 ChatState。 */
class PmPopup {
    enum class Mode { CLOSED, CONTACTS, PICKER }
    sealed interface Action {
        data object None : Action
        data object Refresh : Action
        data class Select(val id: String) : Action
        data class Remove(val name: String) : Action
    }

    var mode = Mode.CLOSED
        private set
    private var contactOffset = 0
    private var pickerOffset = 0
    var query = ""
        set(value) { if (value != field) pickerOffset = 0; field = value }

    fun open() { mode = Mode.CONTACTS }
    fun close() { mode = Mode.CLOSED; contactOffset = 0; pickerOffset = 0; query = "" }
    /** 箭头永远只开关列表，不选中 pm 汇总。 */
    fun toggle() { if (mode == Mode.CLOSED) open() else close() }

    fun mainClick(selected: String, contacts: List<String>): Action {
        if (selected == "pm" || selected.startsWith("pm:")) { toggle(); return Action.None }
        val recent = contacts.firstOrNull() ?: run { open(); return Action.Select("pm") }
        close()
        return Action.Select("pm:$recent")
    }

    data class Frame(
        val mode: Mode, val x: Int, val width: Int, val top: Int, val bottom: Int,
        val names: List<String>, val offset: Int, val maxOffset: Int, val query: String, val emptyText: String?,
    ) {
        val bodyY get() = top + 1 + ROW
        val footerY get() = bottom - 1 - ROW
        val closeX get() = x + width - 1 - CLOSE_WIDTH
        fun contains(px: Double, py: Double) = px >= x && px < x + width && py >= top && py < bottom
    }

    /** anchorX/anchorTop 是私聊页签左上角 GUI 坐标。只布局整行，不让绘制与命中出现半行偏差。 */
    fun layout(screenWidth: Int, anchorX: Int, anchorTop: Int, contacts: List<String>, onlinePlayers: List<String>?, self: String?): Frame? {
        if (mode == Mode.CLOSED) return null
        val width = minOf(146, screenWidth - 4)
        val bottom = anchorTop - 1
        val capacity = ((bottom - 4) / ROW - 2).coerceIn(0, 10)
        if (width < 2 || bottom < 4 + ROW * 2) return null
        val picker = mode == Mode.PICKER
        val entries = if (picker) onlinePlayers.orEmpty().filter {
            !it.equals(self, ignoreCase = true) && it.contains(query.trim(), ignoreCase = true)
        } else contacts
        val count = entries.size.coerceAtLeast(1).coerceAtMost(capacity)
        val maxOffset = (entries.size - count).coerceAtLeast(0)
        val offset = (if (picker) pickerOffset else contactOffset).coerceIn(0, maxOffset)
        if (picker) pickerOffset = offset else contactOffset = offset
        val empty = when {
            entries.isNotEmpty() -> null
            !picker -> "暂无最近联系人"
            onlinePlayers == null -> "尚未收到在线名单"
            query.isNotBlank() -> "没有匹配的玩家"
            else -> "没有其他在线玩家"
        }
        return Frame(mode, anchorX.coerceIn(2, screenWidth - width - 2), width, bottom - 2 - (count + 2) * ROW,
            bottom, entries.subList(offset, minOf(entries.size, offset + count)), offset, maxOffset, query, empty)
    }

    fun scroll(f: Frame, x: Double, y: Double, dy: Double): Boolean {
        if (!f.contains(x, y) || f.mode != mode) return false
        val offset = (f.offset + if (dy > 0) -1 else if (dy < 0) 1 else 0).coerceIn(0, f.maxOffset)
        if (mode == Mode.PICKER) pickerOffset = offset else contactOffset = offset
        return true
    }

    /** null 是外部点击；None 是已消费但父层无需操作。 */
    fun click(f: Frame, x: Double, y: Double, button: Int): Action? {
        if (!f.contains(x, y) || f.mode != mode) return null
        if (x < f.x + 1 || x >= f.x + f.width - 1 || y < f.top + 1 || y >= f.bottom - 1) return Action.None
        val picker = mode == Mode.PICKER
        if (y < f.bodyY) {
            if (button == 0 && !picker) { close(); return Action.Select("pm") }
        } else if (y >= f.footerY) {
            if (button == 0) {
                if (picker) open() else { mode = Mode.PICKER; query = ""; pickerOffset = 0; return Action.Refresh }
            }
        } else {
            val name = f.names.getOrNull((y.toInt() - f.bodyY) / ROW) ?: return Action.None
            if (!picker && (button == 2 || button == 0 && x >= f.closeX)) return Action.Remove(name)
            if (button == 0) { close(); return Action.Select("pm:$name") }
        }
        return Action.None
    }

    companion object { const val ROW = 14; private const val CLOSE_WIDTH = 14 }
}
