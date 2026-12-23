package cn.zenoxs.tslmod.chat

/**
 * 原版聊天流里“非频道”消息（系统公告、死亡提示、指令回执…）的透传判定与去重（方案 A）。
 *
 * 服务端给装了 TSLmod 的客户端发频道消息时，原版聊天和 `tsl:chat_channel` 协议包**各发一份**；
 * 非频道消息只走原版。于是：
 *
 * - 协议 [channelMessage] 到达：先配对还在待定缓冲里的原版镜像（零闪烁）；再撤回窗口内误透传的副本；
 *   都没有就把指纹登记进短期窗口，按条计数，留给稍后到达的原版镜像消费。
 * - 原版 [vanillaMessage] 到达：命中窗口里的协议指纹就是频道镜像，直接消费；否则进待定缓冲。
 * - 配对成功的原版消息按 messageId 留在 [mirror]，分栏借它显示，保留其他 Mod 加上的头像、时间戳与高亮。
 * - [tick]：待定超过 [holdTicks] 个客户端 tick 且超过 [holdMillis] 仍无协议配对，才确认是系统消息，写入 [items]。
 *
 * 匹配允许原版比协议多一个前置频道标签（`[全服] `、`【本服】`、`「小镇」` 等，服务端可能 stripChannelTag），
 * 标签之前还可以有其他 Mod 插入的时间戳与 `[!]` 高亮标记。
 * 已知限制：2 秒内若一条系统消息与某条频道消息正文完全相同且带任意前置标签，可能先消费掉该频道指纹。
 *
 * 排序：系统行的 [Item.timestamp] 是“到达时刻换算到服务端时间轴”的估计。首条实时协议包到达前无法校时，
 * 先按本地墙钟估计，校时后统一重算，避免本地时钟偏快把系统行排到之后的频道行后面。
 * 纯逻辑：`now` 是单调时钟毫秒，`wall` 是墙钟毫秒（只用于排序时间戳估计）；只在客户端主线程使用。
 */
class ChatPassthrough<T : Any>(
    private val windowMillis: Long = WINDOW_MILLIS,
    private val holdMillis: Long = HOLD_MILLIS,
    private val holdTicks: Int = HOLD_TICKS,
    private val limit: Int = LIMIT,
    private val mirrorLimit: Int = MIRROR_LIMIT,
) {
    /** 已确认的系统消息。[timestamp] 是换算到服务端时间轴的估计值，用来与频道行按到达顺序混排。 */
    class Item<T> internal constructor(
        val id: String,
        val payload: T,
        timestamp: Long,
        internal val key: Key,
        internal val arrivedAt: Long,
        internal val wall: Long,
    ) {
        var timestamp: Long = timestamp
            internal set
    }

    internal class Key(private val full: String) {
        private val bare = tagless(full)
        /** 原文，以及逐个剥掉时间戳 / 高亮前缀后的文本。 */
        private val forms = generateSequence(full, ::stripDecoration).take(MAX_DECORATIONS + 1)
            .filterIndexed { i, text -> i == 0 || text.length >= MIN_STRIPPED }.toList()

        /** this 是原版文本、[proto] 是协议文本：原版剥掉第三方前缀后，两侧相等或任一侧再去掉频道标签后相等。 */
        fun mirrors(proto: Key) = forms.any { it == proto.full || it == proto.bare || tagless(it) == proto.full }
    }

    private class Proto(val id: String, val key: Key, val at: Long)
    private class Pending<T>(val key: Key, val payload: T, val at: Long, val tick: Long, val wall: Long, var timestamp: Long)

    private val recent = ArrayDeque<Proto>()
    private val pending = ArrayDeque<Pending<T>>()
    private val shown = ArrayDeque<Item<T>>()
    private val mirrors = LinkedHashMap<String, T>()
    private var ticks = 0L
    private var seq = 0L
    private var offset = 0L // 服务端时间 − 本地墙钟，取最近一条实时协议消息。
    private var calibrated = false
    private var latestLive = Long.MIN_VALUE // 已见的最新实时频道时间戳：之后到达的系统行不排到它前面。
    private var lastEstimate = Long.MIN_VALUE // 上一条系统行的估计：系统行之间保持到达顺序。

    /** 最旧在前，最多 [limit] 条。 */
    val items: List<Item<T>> get() = shown

    /** 还在待定缓冲中的原版消息条数（仅供测试/诊断）。 */
    val pendingCount: Int get() = pending.size

    /** 与协议消息 [messageId] 配对的原版消息；历史、未配对或已撤回时为 null，显示协议原文。 */
    fun mirror(messageId: String): T? = mirrors[messageId]

    private fun bind(messageId: String, payload: T) {
        mirrors[messageId] = payload
        if (mirrors.size > mirrorLimit) mirrors.remove(mirrors.keys.first())
    }

    /**
     * 一条实时频道协议消息到达。[text] 为协议行的纯文本（无法解码时传 null，只用于时间轴校准）。
     * 返回 true 表示已显示的系统行有变化（撤回了误透传的副本，或首次校时重排），调用方需要刷新分栏。
     */
    fun channelMessage(messageId: String, text: String?, serverTimestamp: Long, now: Long, wall: Long): Boolean {
        expire(now)
        offset = serverTimestamp - wall
        val rebased = if (calibrated) false else calibrate()
        if (serverTimestamp > latestLive) latestLive = serverTimestamp
        val key = key(text ?: return rebased) ?: return rebased
        // 旧服会把同一条消息在 global / local 各发一次，原版只有一份，不能重复登记指纹。
        if (messageId in mirrors || recent.any { it.id == messageId }) return rebased
        val waiting = pending.indexOfFirst { it.key.mirrors(key) }
        if (waiting >= 0) { bind(messageId, pending.removeAt(waiting).payload); return rebased }
        // 网络极端抖动：协议包晚于待定缓冲才到，撤回最近一条误透传的副本（窗口从原版到达时算起）。
        val leaked = shown.indexOfLast { now - it.arrivedAt <= windowMillis && it.key.mirrors(key) }
        if (leaked >= 0) { bind(messageId, shown.removeAt(leaked).payload); return true }
        recent.addLast(Proto(messageId, key, now))
        return rebased
    }

    /** 首次校时：把此前按本地墙钟估计的系统行换算到服务端时间轴，仍保持到达顺序。 */
    private fun calibrate(): Boolean {
        calibrated = true
        lastEstimate = Long.MIN_VALUE
        for (item in shown) { item.timestamp = maxOf(item.wall + offset, lastEstimate); lastEstimate = item.timestamp }
        for (p in pending) { p.timestamp = maxOf(p.wall + offset, lastEstimate); lastEstimate = p.timestamp }
        return shown.isNotEmpty()
    }

    /** 原版删除了某些消息（如带签名玩家消息被撤回）：撤掉待定与已显示的副本，借用它的频道行退回协议原文。返回显示是否变化。 */
    fun retract(predicate: (T) -> Boolean): Boolean {
        pending.removeAll { predicate(it.payload) }
        val unbound = mirrors.values.removeAll { predicate(it) }
        return shown.removeAll { predicate(it.payload) } || unbound
    }

    /** 原版聊天收到一条消息。返回 true 表示它是已到达协议消息的镜像：不透传，且该频道行需要刷新为原版内容。 */
    fun vanillaMessage(text: String, payload: T, now: Long, wall: Long): Boolean {
        expire(now)
        val key = key(text) ?: Key("")
        val proto = recent.indexOfFirst { key.mirrors(it.key) }
        if (proto >= 0) { bind(recent.removeAt(proto).id, payload); return true }
        val estimate = maxOf(wall + offset, latestLive, lastEstimate)
        lastEstimate = estimate
        pending.addLast(Pending(key, payload, now, ticks, wall, estimate))
        return false
    }

    /** 每个客户端 tick 调用一次；返回本次确认为系统消息并写入 [items] 的条目（按到达顺序）。 */
    fun tick(now: Long): List<Item<T>> {
        ticks++
        expire(now)
        if (pending.isEmpty()) return emptyList()
        val flushed = mutableListOf<Item<T>>()
        while (pending.isNotEmpty()) {
            val p = pending.first()
            if (ticks - p.tick < holdTicks || now - p.at < holdMillis) break
            pending.removeFirst()
            val item = Item("$ID_PREFIX${seq++}", p.payload, p.timestamp, p.key, p.at, p.wall)
            shown.addLast(item); flushed += item
            while (shown.size > limit) shown.removeFirst()
        }
        return flushed.filter { it in shown }
    }

    /** 切服 / 断线重连：清空透传缓存与全部去重状态。 */
    fun reset() {
        recent.clear(); pending.clear(); shown.clear(); mirrors.clear()
        ticks = 0; seq = 0; offset = 0; calibrated = false
        latestLive = Long.MIN_VALUE; lastEstimate = Long.MIN_VALUE
    }

    private fun expire(now: Long) {
        while (recent.isNotEmpty() && now - recent.first().at > windowMillis) recent.removeFirst()
    }

    companion object {
        const val WINDOW_MILLIS = 2_000L
        const val HOLD_MILLIS = 100L
        const val HOLD_TICKS = 2
        const val LIMIT = 100
        const val MIRROR_LIMIT = 1024
        /** 剥掉前缀后短于此长度的正文不参与配对：频道行至少含玩家名，过短只会误撞系统消息。 */
        private const val MIN_STRIPPED = 3
        /** 最多剥几个第三方前缀（两个 Mod 的时间戳 + 高亮标记）。 */
        private const val MAX_DECORATIONS = 3
        /** 系统行在分栏里的 id 前缀；协议 messageId 由服务端生成，不会以它开头的冲突无害（只影响淡出 tick 复用）。 */
        const val ID_PREFIX = "tslmod:sys:"

        private val colorCode = Regex("§.?")
        private val space = Regex("[\\s\\u00A0\\u3000]+")
        private val tag = Regex("^(\\[[^\\]]{1,24}]|【[^】]{1,24}】|「[^」]{1,24}」)\\s*")
        val ZERO_WIDTH = Regex("[\\u200B-\\u200D\\uFEFF]")

        private const val DATE = "\\d{1,4}[-/.年月]\\d{1,2}(?:[-/.月]\\d{1,4})?日?"
        private const val CLOCK = "(?:[01]?\\d|2[0-3]):[0-5]\\d(?::[0-5]\\d(?:\\.\\d{1,3})?)?(?: ?[AaPp][Mm])?"
        private const val MOMENT = "(?:$DATE[ T,]*)?$CLOCK"
        private val stamp = Regex("^(?:[\\[(<【（「] ?$MOMENT ?[\\])>】）」] ?|$MOMENT )")
        /** Chat Tools 关键词高亮的默认前缀，可能在时间戳前或后。 */
        private val highlight = Regex("^\\[!] ?")

        /** 去色码与零宽字符、合并空白、去首尾空白。 */
        fun normalize(text: String): String =
            text.replace(colorCode, "").replace(ZERO_WIDTH, "").replace(space, " ").trim()

        /** 开头（允许先有高亮标记）是否已带时间戳。 */
        fun hasTimestamp(text: String): Boolean = stamp.containsMatchIn(normalize(text).replace(highlight, ""))

        private fun stripDecoration(normalized: String): String? =
            (stamp.find(normalized) ?: highlight.find(normalized))?.let { normalized.substring(it.range.last + 1) }

        private fun tagless(normalized: String): String? = stripTag(normalized)?.takeIf { it.length >= MIN_STRIPPED }

        /** 去掉一个前置频道标签；没有标签或去掉后为空时返回 null。 */
        fun stripTag(normalized: String): String? =
            tag.find(normalized)?.let { normalized.substring(it.range.last + 1).trim() }?.takeIf { it.isNotEmpty() }

        internal fun key(text: String): Key? {
            val full = normalize(text)
            if (full.isEmpty()) return null
            return Key(full)
        }
    }
}
