package cn.zenoxs.tslmod.chat

/** All requests share 8 packets/s; history and online requests have additional cooldowns. */
class SendBudget {
    private val sent = ArrayDeque<Long>(8)
    private var historyAt: Long? = null
    private var onlineAt: Long? = null

    fun admit(now: Long, history: Boolean = false, online: Boolean = false): Boolean {
        while (sent.isNotEmpty() && now - sent.first() >= SECOND) sent.removeFirst()
        if (sent.size >= 8 || history && historyAt?.let { now - it < SECOND } == true) return false
        if (online && onlineAt?.let { now - it < 5 * SECOND } == true) return false
        sent.addLast(now)
        if (online) onlineAt = now
        if (history) historyAt = now
        return true
    }

    private companion object { const val SECOND = 1_000_000_000L }
}
