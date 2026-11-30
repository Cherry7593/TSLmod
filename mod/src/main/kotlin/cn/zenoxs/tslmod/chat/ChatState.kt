package cn.zenoxs.tslmod.chat

/** Connection-local, owned by the client thread. Selection never changes the server's speaking channel. */
class ChatState {
    var ready = false
        private set
    var channels: List<Channel> = emptyList()
        private set
    var selected = "all"
        private set
    var activeChannel = "global"
        private set
    var pmTarget: String? = null
        private set
    var recentPeer: String? = null
        private set

    private var pendingState: Packet.State? = null
    private data class Entry(val line: ChatLine, val live: Boolean, var unread: Boolean)
    private val visible = mutableMapOf<String, LinkedHashMap<String, Entry>>()
    private val pendingHistory = mutableMapOf<String, LinkedHashMap<String, ChatLine>>()
    private val order = compareBy(ChatLine::timestamp) // Stable for rows in the same millisecond.

    fun accept(packet: Packet, browsing: Boolean = true) {
        when (packet) {
            is Packet.State -> acceptState(packet)
            is Packet.Message -> if (subscribed(packet.channel)) acceptLive(packet.channel, packet.line, browsing)
            is Packet.History -> if (packet.channel != "pm" && subscribed(packet.channel)) acceptHistory(packet)
        }
    }

    private fun subscribed(id: String) = ready && channels.any { it.id == id && !it.muted }

    private fun acceptState(p: Packet.State) {
        val previous = pendingState
        pendingState = null // A mismatched continuation aborts the assembly, not the published state.
        val rows = if (p.first) p.channels else {
            if (previous == null || previous.activeChannel != p.activeChannel || previous.pmTarget != p.pmTarget) return
            previous.channels + p.channels
        }
        if (rows.size > 4 || rows.distinctBy(Channel::id).size != rows.size) return
        if (!p.last) { pendingState = p.copy(channels = rows.toList()); return }

        channels = rows.toList(); activeChannel = p.activeChannel; pmTarget = p.pmTarget; ready = true
        val allowed = channels.mapTo(mutableSetOf(), Channel::id)
        visible.keys.retainAll(allowed)
        pendingHistory.keys.removeIf { !subscribed(it) }
        if ("pm" !in allowed) recentPeer = null
        if (selected != "all" && selected.substringBefore(':') !in allowed) select("all")
    }

    private fun acceptLive(id: String, line: ChatLine, browsing: Boolean) {
        val buffer = visible.getOrPut(id) { linkedMapOf() }
        val previous = buffer[line.messageId]
        if (previous != null) {
            // A history row can race ahead of its live echo. Keep it through later refreshes.
            if (!previous.live) buffer[line.messageId] = previous.copy(line = line, live = true)
            return
        }
        if (id == "pm" && line.pmPeer != null) recentPeer = line.pmPeer
        buffer[line.messageId] = Entry(line, live = true, unread = !browsing || selected == "all" || !matches(selected, id, line))
        if (buffer.size > LIMIT) buffer.remove(buffer.values.minBy { it.line.timestamp }.line.messageId)
    }

    private fun acceptHistory(p: Packet.History) {
        if (p.first) pendingHistory[p.channel] = linkedMapOf()
        val staged = pendingHistory[p.channel] ?: return
        // Server rows arrive oldest first. Keep a bounded tail even if last never comes.
        for (line in p.messages) {
            staged.putIfAbsent(line.messageId, line)
            if (staged.size > LIMIT) staged.remove(staged.keys.first())
        }
        if (!p.last) return
        pendingHistory.remove(p.channel)
        val merged = staged.mapValuesTo(linkedMapOf()) { Entry(it.value, live = false, unread = false) }
        visible[p.channel]?.forEach { (id, entry) -> if (entry.live) merged[id] = entry }
        visible[p.channel] = merged.values.sortedBy { it.line.timestamp }.takeLast(LIMIT)
            .associateByTo(linkedMapOf()) { it.line.messageId }
    }

    private fun matches(view: String, channel: String, line: ChatLine) = view == "all" || view == channel ||
        (channel == "pm" && view.startsWith("pm:") && line.pmPeer?.equals(view.substringAfter(':'), ignoreCase = true) == true)

    private fun entries(id: String): Sequence<Entry> = visible.asSequence().flatMap { (key, buffer) ->
        buffer.values.asSequence().filter { matches(id, key, it.line) }
    }

    fun lines(id: String): List<ChatLine> = entries(id).map { it.line }.sortedWith(order).toList()
    fun unread(id: String): Int = if (id == "all") 0 else entries(id).count { it.unread }

    fun markSelectedRead() {
        if (selected != "all") entries(selected).forEach { it.unread = false }
    }

    fun discardPartial() { pendingState = null; pendingHistory.clear() }

    /** `pm` shows all private lines; `pm:<name>` limits the view to a known peer, case-insensitively. */
    fun select(id: String) {
        if (id != "all" && channels.none { it.id == id } && !(id.startsWith("pm:") && entries(id).any())) return
        selected = id
        markSelectedRead()
    }

    fun awaitSnapshot() {
        ready = false
        discardPartial()
    }

    fun reset() {
        awaitSnapshot(); visible.clear(); channels = emptyList()
        selected = "all"; activeChannel = "global"; pmTarget = null; recentPeer = null
    }

    private companion object { const val LIMIT = 100 }
}
