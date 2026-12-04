package cn.zenoxs.tslmod.client

import kotlin.math.ceil

object ChatAlertSummary {
    fun labels(pmUnread: Int, mentions: Int): List<String> = buildList {
        ChatTabLayout.badgeText(pmUnread)?.let { add("私聊 +$it") }
        ChatTabLayout.badgeText(mentions)?.let { add("@你 +$it") }
    }

    /** Vanilla draws closed chat upwards from H-40. Reserve one small gap above the occupied rows. */
    fun top(height: Int, rows: Int, lineHeight: Int, scale: Double, pillHeight: Int): Int =
        (height - 40 - ceil(rows * lineHeight * scale).toInt() - 3 - pillHeight).coerceAtLeast(2)
}
