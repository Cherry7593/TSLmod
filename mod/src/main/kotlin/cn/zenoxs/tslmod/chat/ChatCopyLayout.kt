package cn.zenoxs.tslmod.chat

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

object ChatCopyLayout {
    // Only strip legacy formatting in the original body. A player's own [HH:mm] is ordinary text.
    private val legacyStyle = Regex("§[0-9a-fk-or]", RegexOption.IGNORE_CASE)
    fun clipboardText(originalBody: String) = originalBody.replace(legacyStyle, "")

    private val clock = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    fun timestamp(millis: Long, zone: ZoneId = ZoneId.systemDefault()) =
        "[${clock.format(Instant.ofEpochMilli(millis).atZone(zone))}] "

    /** 开启自带时间戳时是否要加：[vanillaText] 是显示用的原版消息文本（协议原文传 null），其他 Mod 已加过就不重复。 */
    fun needsTimestamp(enabled: Boolean, vanillaText: String?): Boolean =
        enabled && (vanillaText == null || !ChatPassthrough.hasTimestamp(vanillaText))

    /** 原版先按 float 缩放取整底边，再自下向上画 [top, bottom) 行。队列提示不属于消息。 */
    fun lineIndex(y: Double, height: Int, scale: Float, lineHeight: Int, page: Int, scroll: Int, size: Int): Int? {
        if (scale <= 0f || lineHeight <= 0) return null
        val bottom = floor((height - 40) / scale)
        val row = ceil((bottom - y / scale) / lineHeight).toInt() - 1
        return (scroll + row).takeIf { row in 0 until page && it in 0 until size }
    }

    /** 仅 1.21.11：显示队列逆序，当前消息的最下行（endOfEntry）先于其余折行。 */
    inline fun messageIndex(line: Int, endOfEntry: (Int) -> Boolean): Int = (0..line).count(endOfEntry) - 1
}
