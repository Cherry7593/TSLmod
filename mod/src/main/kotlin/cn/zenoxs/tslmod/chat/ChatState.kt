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
    private data class Contact(val name: String, val latest: Long?)
    private val peers = mutableListOf<Contact>() // Newest message first; manually opened peers without messages last.
    // Ten rows fit in the popup; overflow must remain reachable by scrolling (including its unread).
    var contacts: List<String> = emptyList()
        private set
    val recentPeer: String? get() = peers.firstOrNull { it.latest != null }?.name
    private val pmUnread = mutableMapOf<String?, Int>() // null is a legacy PM with no peer metadata.

    private var roster: Map<String, String>? = null
    private var pendingRoster: MutableMap<String, String>? = null
    // Keep the published list immutable and reuse it between render frames.
    var onlinePlayers: List<String>? = null
        private set
    fun isOnline(name: String): Boolean? = roster?.containsKey(name.lowercase())

    private var pendingSwitch: String? = null // Last request actually put on the wire, not the last clicked view.
    fun switchSent(id: String) { pendingSwitch = id }

    enum class PmBlock(val label: String) { OFFLINE("离线"), UNCONFIRMED("未锁定") }

    /** Browsing a peer never licenses sending to the last public/PM target. Commands stay vanilla. */
    fun pmBlock(): PmBlock? {
        if (!ready) return null
        val peer = selected.takeIf { it.startsWith("pm:") }?.substringAfter(':')
        val target = peer ?: pmTarget ?: return null
        if (isOnline(target) == false) return PmBlock.OFFLINE
        if (peer != null && (pendingSwitch != null || !peer.equals(pmTarget, true) || channels.none { it.id == "pm" && it.canSpeak }))
            return PmBlock.UNCONFIRMED
        return null
    }

    private var pendingState: Packet.State? = null
    private data class Entry(val line: ChatLine, val live: Boolean, var unread: Boolean)
    private val visible = mutableMapOf<String, LinkedHashMap<String, Entry>>()
    private val pendingHistory = mutableMapOf<String, LinkedHashMap<String, ChatLine>>()
    private val order = compareBy(ChatLine::timestamp) // Stable for rows in the same millisecond.

    fun accept(packet: Packet, browsing: Boolean = true) {
        when (packet) {
            is Packet.OnlinePlayers -> if (ready && channels.any { it.id == "pm" }) acceptOnline(packet)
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
        val confirmed = pmTarget?.let { "pm:$it" } ?: activeChannel
        if (confirmed.equals(pendingSwitch, true)) pendingSwitch = null
        val allowed = channels.mapTo(mutableSetOf(), Channel::id)
        visible.keys.retainAll(allowed)
        pendingHistory.keys.removeIf { !subscribed(it) }
        if ("pm" !in allowed) { peers.clear(); contacts = emptyList(); pmUnread.clear(); clearRoster() }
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
        val unread = !browsing || selected == "all" || !matches(selected, id, line)
        if (id == "pm") {
            line.pmPeer?.let { remember(it, line.timestamp) }
            if (unread) pmUnread.merge(line.pmPeer?.lowercase(), 1, Int::plus)
        }
        buffer[line.messageId] = Entry(line, live = true, unread = id != "pm" && unread)
        if (buffer.size > LIMIT) buffer.remove(buffer.values.minBy { it.line.timestamp }.line.messageId)
    }

    private fun remember(name: String, time: Long? = null): Contact {
        val previous = peers.firstOrNull { it.name.equals(name, ignoreCase = true) }
        if (previous != null && (time == null || previous.latest != null && previous.latest > time)) return previous
        peers.remove(previous)
        val contact = Contact(previous?.name ?: name, time)
        val at = peers.indexOfFirst { it.latest == null || time != null && it.latest <= time }
        peers.add(if (at < 0) peers.size else at, contact)
        contacts = peers.map { it.name }
        return contact
    }

    fun closeContact(name: String) {
        if (peers.removeIf { it.name.equals(name, ignoreCase = true) }) contacts = peers.map { it.name }
        pmUnread.remove(name.lowercase())
        if (selected.equals("pm:$name", ignoreCase = true)) selected = "pm" // Don't mark other peers read on a removal.
    }

    private fun acceptOnline(p: Packet.OnlinePlayers) {
        if (p.first) pendingRoster = linkedMapOf()
        val staged = pendingRoster ?: return
        for (name in p.players) {
            staged.putIfAbsent(name.lowercase(), name)
            if (staged.size > ROSTER_LIMIT) { pendingRoster = null; return }
        }
        if (p.last) { roster = staged; onlinePlayers = staged.values.toList(); pendingRoster = null }
    }

    private fun clearRoster() {
        roster = null; onlinePlayers = null; pendingRoster = null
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
    fun unread(id: String): Int = when {
        id == "all" -> 0
        id == "pm" -> pmUnread.values.sum()
        id.startsWith("pm:") -> pmUnread[id.substringAfter(':').lowercase()] ?: 0
        else -> entries(id).count { it.unread }
    }

    fun markSelectedRead() {
        when {
            selected == "pm" -> pmUnread.clear()
            selected.startsWith("pm:") -> pmUnread.remove(selected.substringAfter(':').lowercase())
            selected != "all" -> entries(selected).forEach { it.unread = false }
        }
    }

    fun discardPartial() { pendingState = null; pendingHistory.clear(); pendingRoster = null }

    /** A valid peer can be opened before its first private message arrives. */
    fun select(id: String) {
        selected = if (id.startsWith("pm:")) {
            val name = id.substringAfter(':')
            if (!ready || channels.none { it.id == "pm" } || !ChatCodec.validPlayer(name)) return
            "pm:${remember(name).name}"
        } else {
            if (id != "all" && channels.none { it.id == id }) return
            id
        }
        markSelectedRead()
    }

    fun awaitSnapshot() {
        ready = false; pendingSwitch = null; clearRoster()
        discardPartial()
    }

    fun reset() {
        awaitSnapshot(); visible.clear(); channels = emptyList()
        peers.clear(); contacts = emptyList(); pmUnread.clear()
        selected = "all"; activeChannel = "global"; pmTarget = null
    }

    private companion object {
        const val LIMIT = 100
        const val ROSTER_LIMIT = 4096
    }
}
