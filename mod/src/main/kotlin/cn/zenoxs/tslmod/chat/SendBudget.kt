package cn.zenoxs.tslmod.chat

/** Sliding window: never outrun the server's 8 packets/s or shared 1 history request/s. No retries. */
class SendBudget {
    private val sent = ArrayDeque<Long>(8)
    private var historyAt: Long? = null

    fun admit(now: Long, history: Boolean = false): Boolean {
        while (sent.isNotEmpty() && now - sent.first() >= SECOND) sent.removeFirst()
        if (sent.size >= 8 || history && historyAt?.let { now - it < SECOND } == true) return false
        sent.addLast(now)
        if (history) historyAt = now
        return true
    }

    private companion object { const val SECOND = 1_000_000_000L }
}
