package cn.zenoxs.tslmod.chat

/** Connection-local, owned by the client thread. Selection never changes the server's speaking channel. */
class ChatState(private val hasDraft: () -> Boolean = { false }) {
    var ready = false
        private set
    var channels: List<Channel> = emptyList()
        private set
    var selected = "" // No synthetic tab before the first catalog, or when it is empty.
        private set
    var activeChannel = "" // No speaking channel until a complete server snapshot.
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

    private val mentions = mutableMapOf<String, Int>()
    // Only these two views share message IDs. Keep their mention sets bounded by the visible rows.
    private val publicMentions = mapOf("global" to mutableSetOf<String>(), "local" to mutableSetOf<String>())
    private fun counterpart(id: String) = when (id) {
        "global" -> "local"
        "local" -> "global"
        else -> null
    }

    fun mentionCount(id: String): Int = publicMentions[id]?.size ?: mentions[id] ?: 0
    val totalMentions: Int get() {
        val global = publicMentions.getValue("global")
        val local = publicMentions.getValue("local")
        return mentions.values.sum() + global.size + local.count { it !in global }
    }

    private var roster: Map<String, String>? = null
    private var pendingRoster: MutableMap<String, String>? = null
    // Keep the published list immutable and reuse it between render frames.
    var onlinePlayers: List<String>? = null
        private set
    fun isOnline(name: String): Boolean? = roster?.containsKey(name.lowercase())

    // Old servers need ordered confirmation. With switchId a newer request supersedes even a lost one.
    private class Switch(val view: String, val number: Long?)
    private var sequence: Long? = null
    private val pending = ArrayDeque<Switch>()
    private var retryRequired = false
    private val confirmed get() = pmTarget?.let { "pm:$it" } ?: activeChannel

    enum class SendBlock(val label: String) {
        OFFLINE("离线"), UNCONFIRMED("未确认"), UNAVAILABLE("不可发言"), RETRY("请重试"), NO_PEER("请选择联系人")
    }

    /** The target chip and Enter guard must agree, even after a failed switch back to the old ACK. */
    fun sendBlock(): SendBlock? {
        if (!ready) return if (retryRequired) SendBlock.RETRY else null
        val id = selected.substringBefore(':')
        val peer = if (id == "pm") selected.substringAfter(':', "").ifEmpty { pmTarget } else null
        if (peer != null && isOnline(peer) == false) return SendBlock.OFFLINE
        if (channels.none { it.id == id && it.canSpeak }) return SendBlock.UNAVAILABLE
        if (retryRequired) return SendBlock.RETRY
        if (pending.isNotEmpty() || pendingState != null) return SendBlock.UNCONFIRMED
        if (id == "pm" && peer == null) return SendBlock.NO_PEER
        if (id != activeChannel || !peer.equals(pmTarget, ignoreCase = true)) return SendBlock.UNCONFIRMED
        return null
    }

    fun blockSubmit(text: String, tabsEnabled: Boolean): Boolean =
        (tabsEnabled || retryRequired || pending.isNotEmpty()) && !text.trimStart().startsWith('/') && sendBlock() != null

    private class Snapshot(val active: String, val target: String?, val expected: Switch?, val number: Long?) {
        val rows = linkedMapOf<String, Channel>()
        var size = 0
    }
    private var pendingState: Snapshot? = null
    private data class Entry(val line: ChatLine, val live: Boolean, var unread: Boolean)
    private val visible = mutableMapOf<String, LinkedHashMap<String, Entry>>()
    /** 私聊按对象独立缓存（key 为小写玩家名，null 兜底无 peer 的遗留包），尾端为最近活跃对象。 */
    private val pmBuckets = linkedMapOf<String?, LinkedHashMap<String, Entry>>()
    private val pendingHistory = mutableMapOf<String, LinkedHashMap<String, ChatLine>>()
    private val order = compareBy(ChatLine::timestamp) // Stable for rows in the same millisecond.

    fun accept(packet: Packet, browsing: Boolean = true, self: String? = null, plainText: (ChatLine) -> String? = { null }) {
        when (packet) {
            is Packet.OnlinePlayers -> if (ready) acceptOnline(packet) // Also feeds @ completion on servers without PM.
            is Packet.State -> acceptState(packet, browsing)
            is Packet.Message -> if (subscribed(packet.channel)) acceptLive(packet.channel, packet.line, browsing, self, plainText)
            is Packet.History -> if (packet.channel != "pm" && subscribed(packet.channel)) acceptHistory(packet)
        }
    }

    private fun subscribed(id: String) = ready && channels.any { it.id == id && !it.muted }

    private fun acceptState(p: Packet.State, browsing: Boolean) {
        val batch = if (p.first) Snapshot(p.activeChannel, p.pmTarget, pending.firstOrNull(), p.switchId) else pendingState ?: return
        pendingState = null // A mismatched or invalid continuation aborts only the unpublished batch.
        if (batch.active != p.activeChannel || batch.target != p.pmTarget || batch.number != p.switchId) return
        for (ch in p.channels) {
            // Bound fragmented metadata, even if last never arrives; no channel-name or four-row limit.
            batch.size += 64 + ch.id.length + ch.label.length + ch.color.length
            if (batch.size > SNAPSHOT_BUDGET || batch.rows.put(ch.id, ch) != null) return
        }
        if (!p.last) { pendingState = batch; return }

        if (p.switchId != null) sequence = maxOf(sequence ?: 0, p.switchId)
        val hadPm = channels.any { it.id == "pm" }
        val previous = confirmed
        val hadActive = channels.any { it.id == activeChannel }
        channels = batch.rows.values.toList(); activeChannel = p.activeChannel; pmTarget = p.pmTarget; ready = true
        val allowed = batch.rows.keys
        visible.keys.retainAll(allowed)
        if ("pm" !in allowed) pmBuckets.clear()
        mentions.keys.removeIf { batch.rows[it]?.muted != false }
        publicMentions.forEach { (id, ids) -> if (batch.rows[id]?.muted != false) ids.clear() }
        pendingHistory.keys.removeIf { batch.rows[it]?.muted != false }
        if (hadPm && "pm" !in allowed) { peers.clear(); contacts = emptyList(); pmUnread.clear(); clearRoster() }
        val changed = !hadActive || !previous.equals(confirmed, true)
        // Never redirect a draft already being composed, e.g. a PM when the server returns to global.
        if (hadActive && changed && pending.isEmpty() && hasDraft()) retryRequired = true
        val switching = pending.isNotEmpty() || retryRequired
        // A snapshot already in progress at click time cannot acknowledge the new request.
        if (batch.expected != null && batch.expected === pending.firstOrNull() && batch.expected.number == p.switchId &&
            activeChannel in allowed && confirmed.equals(batch.expected.view, true)) pending.removeFirst()
        if (pending.removeAll { it.view.substringBefore(':') !in allowed }) retryRequired = true

        // Follow server commands, but never replace a newer click with an intermediate ACK.
        if (!switching && activeChannel in allowed && (changed || selected.substringBefore(':') !in allowed)) {
            selected = pmTarget?.let { "pm:${remember(it).name}" } ?: activeChannel
            if (browsing) markSelectedRead()
        } else if (selected.substringBefore(':') !in allowed) {
            // A fallback is only a view, never evidence that the server switched to it.
            selected = if ("global" in allowed) "global" else allowed.firstOrNull().orEmpty()
        }
    }

    private fun acceptLive(id: String, line: ChatLine, browsing: Boolean, self: String?, plainText: (ChatLine) -> String?) {
        val peerKey = if (id == "pm") line.pmPeer?.lowercase() else null
        val buffer = if (id == "pm") pmBuckets[peerKey] else visible[id]
        val other = counterpart(id)
        val mirror = other?.let { visible[it]?.get(line.messageId) }
        val viewing = browsing && matches(selected, id, line)
        val previous = buffer?.get(line.messageId)
        if (viewing && other != null) {
            markRead(id, line.messageId)
            markRead(other, line.messageId)
        }
        if (previous != null) {
            // A history row can race ahead of its live echo. Keep it through later refreshes.
            if (!previous.live) buffer[line.messageId] = previous.copy(line = line, live = true)
            return
        }
        // A legacy global/local mirror of an already read line must not alert again.
        val unread = !viewing && mirror?.unread != false
        if (id != "pm" && unread && self != null && !self.equals(line.senderName, true) &&
            plainText(line)?.let { ChatMentions.contains(it, self) } == true) {
            publicMentions[id]?.add(line.messageId) ?: mentions.merge(id, 1, Int::plus)
        }
        val target = if (id == "pm") {
            line.pmPeer?.let { remember(it, line.timestamp) }
            if (unread) pmUnread.merge(peerKey, 1, Int::plus)
            touchPmBucket(peerKey)
        } else {
            visible.getOrPut(id) { linkedMapOf() }
        }
        target[line.messageId] = Entry(line, live = true, unread = id != "pm" && unread)
        if (target.size > LIMIT) {
            val oldest = target.values.minBy { it.line.timestamp }.line.messageId
            target.remove(oldest)
            publicMentions[id]?.remove(oldest)
        }
    }

    /** 刷新指定私聊对象的缓存桶至队尾（最近活跃），超出桶上限时淘汰最久不活跃的非当前查看桶。 */
    private fun touchPmBucket(peerKey: String?): LinkedHashMap<String, Entry> {
        val bucket = pmBuckets.remove(peerKey) ?: linkedMapOf()
        pmBuckets[peerKey] = bucket
        if (pmBuckets.size > PM_BUCKET_LIMIT) {
            val activeKey = selected.takeIf { it.startsWith("pm:") }?.substringAfter(':')?.lowercase()
            val it = pmBuckets.keys.iterator()
            while (it.hasNext()) {
                val key = it.next()
                if (key != peerKey && key != activeKey) { it.remove(); break }
            }
        }
        return bucket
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
        publicMentions[p.channel]?.retainAll(visible.getValue(p.channel).keys)
    }

    private fun matches(view: String, channel: String, line: ChatLine) = view == channel ||
        // 综合同屏显示全部私聊，看着综合就算看过。
        (channel == "pm" && (view == "global" ||
            view.startsWith("pm:") && line.pmPeer?.equals(view.substringAfter(':'), ignoreCase = true) == true))

    private fun entries(id: String): Sequence<Entry> = when {
        id == "pm" -> pmBuckets.values.asSequence().flatMap { it.values.asSequence() }
        id.startsWith("pm:") -> pmBuckets[id.substringAfter(':').lowercase()]?.values?.asSequence() ?: emptySequence()
        else -> visible[id]?.values?.asSequence() ?: emptySequence()
    }

    /** 综合在公屏之外混入全部私聊（只影响显示，发言目标仍是公屏）。 */
    fun lines(id: String): List<ChatLine> {
        val rows = if (id == "global") entries(id) + entries("pm") else entries(id)
        return rows.map { it.line }.sortedWith(order).toList().takeLast(LIMIT)
    }
    fun unread(id: String): Int = when {
        id == "pm" -> pmUnread.values.sum()
        id.startsWith("pm:") -> pmUnread[id.substringAfter(':').lowercase()] ?: 0
        else -> visible[id]?.values?.count { it.unread } ?: 0
    }

    private fun markRead(channel: String, messageId: String) {
        visible[channel]?.get(messageId)?.unread = false
        publicMentions[channel]?.remove(messageId)
    }

    fun markSelectedRead() {
        mentions.remove(selected)
        if (selected == "global") pmUnread.clear()
        when {
            selected == "pm" -> pmUnread.clear()
            selected.startsWith("pm:") -> pmUnread.remove(selected.substringAfter(':').lowercase())
            else -> {
                val rows = visible[selected] ?: return
                val other = counterpart(selected)
                for (messageId in rows.keys) {
                    markRead(selected, messageId)
                    if (other != null) markRead(other, messageId)
                }
            }
        }
    }

    fun discardPartial() { pendingState = null; pendingHistory.clear(); pendingRoster = null }

    /** A valid peer can be opened before its first private message arrives. */
    internal fun select(id: String): Boolean {
        val channelId = id.substringBefore(':')
        if (!ready || channels.none { it.id == channelId }) return false
        selected = if (id.startsWith("pm:")) {
            val name = id.substringAfter(':')
            if (!ChatCodec.validPlayer(name)) return false
            "pm:${remember(name).name}"
        } else {
            if (':' in id) return false
            id
        }
        markSelectedRead()
        return true
    }

    fun click(id: String, sendSwitch: (String, String?, Long?) -> Boolean, requestHistory: (String) -> Unit = {}) {
        val refresh = id == selected
        if (!select(id)) {
            // A stale public click after catalog revocation must not leave the previous PM writable.
            if (ready && id == "global") retryRequired = true
            return
        }
        if (id == "pm") return // The private inbox has no switch or history request.
        val channelId = id.substringBefore(':')
        val channel = channels.first { it.id == channelId }
        val peer = if (channelId == "pm") selected.substringAfter(':') else null
        retryRequired = true
        val number = sequence?.plus(1)
        if (channel.canSpeak && (peer == null || isOnline(peer) != false) && pending.size < SWITCH_LIMIT &&
            sendSwitch(channel.id, peer, number)) {
            if (number != null) {
                sequence = number
                pending.clear()
            }
            pending.addLast(Switch(selected, number))
            retryRequired = false
        }
        if (refresh && peer == null && !channel.muted) requestHistory(channel.id)
    }

    private fun clearMentions() {
        mentions.clear()
        publicMentions.values.forEach { it.clear() }
    }

    fun awaitSnapshot() {
        retryRequired = retryRequired || pending.isNotEmpty()
        ready = false; sequence = null; pending.clear(); clearRoster(); clearMentions()
        discardPartial()
    }

    fun reset() {
        awaitSnapshot(); visible.clear(); pmBuckets.clear(); channels = emptyList()
        peers.clear(); contacts = emptyList(); pmUnread.clear()
        selected = ""; activeChannel = ""; pmTarget = null; retryRequired = false
    }

    private companion object {
        const val SWITCH_LIMIT = 64
        const val LIMIT = 100
        const val PM_BUCKET_LIMIT = 64
        const val SNAPSHOT_BUDGET = 1 shl 20 // Aggregate metadata units; see acceptState.
        const val ROSTER_LIMIT = 4096
    }
}
