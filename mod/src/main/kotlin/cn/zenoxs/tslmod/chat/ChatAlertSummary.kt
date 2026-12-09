package cn.zenoxs.tslmod.chat

import kotlin.math.ceil

object ChatAlertSummary {
    fun labels(pmUnread: Int, mentions: Int): List<String> = buildList {
        ChatTabLayout.badgeText(pmUnread)?.let { add("私聊 +$it") }
        ChatTabLayout.badgeText(mentions)?.let { add("@你 +$it") }
    }

    /**
     * 合上聊天框时实际占用的行数。[ages] 是当前 HUD 那个 ChatComponent 的显示行（最新在前）的
     * `guiTicks - addedTime`；原版按下标固定位置画行，所以取最上面那条仍可见（含淡出中）的行。
     */
    fun visibleRows(ages: List<Int>, linesPerPage: Int): Int {
        val shown = ages.take(linesPerPage.coerceAtLeast(0))
        return shown.indexOfLast(ChatFadeTicks::visible) + 1
    }

    /** Vanilla draws closed chat upwards from H-40. Reserve one small gap above the occupied rows. */
    fun top(height: Int, rows: Int, lineHeight: Int, scale: Double, pillHeight: Int): Int =
        (height - 40 - ceil(rows * lineHeight * scale).toInt() - 3 - pillHeight).coerceAtLeast(2)
}
