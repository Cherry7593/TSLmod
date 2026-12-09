package cn.zenoxs.tslmod.chat

/**
 * 分栏消息的淡出起点（原版 GuiMessage.addedTime）。
 *
 * 合上聊天框时原版只画 `guiTicks - addedTime < [FADE_TICKS]` 的行。实时到达的消息记下**首次**到达时的 tick，
 * 之后切页签、补历史、整体重建都复用它；从没实时到达过的纯历史行给一个早已淡出的旧 tick，
 * 按 T 打开聊天框能翻到，但不会在左下角突然弹出一屏旧消息。
 */
class ChatFadeTicks(private val capacity: Int = CAPACITY) {
    private val ticks = LinkedHashMap<String, Int>()

    /** 记录首次实时到达；重复到达（历史回显、重发）不刷新。返回是否是首次记录。 */
    fun arrived(id: String, tick: Int): Boolean {
        if (ticks.putIfAbsent(id, tick) != null) return false
        if (ticks.size > capacity) ticks.remove(ticks.keys.first())
        return true
    }

    fun addedTime(id: String, now: Int): Int = ticks[id] ?: stale(now)

    fun clear() = ticks.clear()

    companion object {
        /** 原版 AlphaCalculator.timeBased：`age / 200` 满 1 时透明度为 0（四个版本一致）。 */
        const val FADE_TICKS = 200
        const val CAPACITY = 1024

        /** 已过淡出期的 tick；留足余量，不依赖 `== 200` 的边界。 */
        fun stale(now: Int): Int = now - FADE_TICKS * 5

        fun visible(age: Int): Boolean = age in 0 until FADE_TICKS
    }
}
