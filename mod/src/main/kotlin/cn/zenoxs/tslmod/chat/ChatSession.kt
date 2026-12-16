package cn.zenoxs.tslmod.chat

/** The play connection owns the conversation; replacing the client level does not start a session. */
class ChatSession<C : Any>(hasDraft: () -> Boolean = { false }, private val clearView: () -> Unit) {
    val state = ChatState(hasDraft)
    var budget = SendBudget()
        private set
    private var owner: C? = null
    private var greeted = false
    private var advertised = false
    private var requestedInitialOnline = false

    fun join(connection: C, hello: () -> Boolean) {
        reset(connection)
        register(connection, hello)
    }

    fun register(connection: C, hello: () -> Boolean) {
        if (owner !== connection) return
        advertised = true
        if (!greeted) greeted = hello() // JOIN may precede Paper's channel advertisement.
    }

    fun unregister(connection: C) {
        if (owner !== connection) return
        advertised = false
        state.awaitSnapshot() // Hide revoked controls, but keep this connection's conversation.
    }

    fun receivingFrom(connection: C?) = connection != null && connection === owner && advertised && greeted

    fun accept(packet: Packet, browsing: Boolean, self: String? = null, plainText: (ChatLine) -> String? = { null }, requestOnline: () -> Unit) {
        state.accept(packet, browsing, self, plainText)
        if (state.ready && !requestedInitialOnline) {
            requestedInitialOnline = true // No retry loop if an old server ignores this request.
            requestOnline()
        }
    }

    fun disconnect(connection: C) {
        if (owner === connection) reset(null)
    }

    private fun reset(next: C?) {
        owner = next
        advertised = false
        greeted = false
        requestedInitialOnline = false
        budget = SendBudget()
        state.reset()
        clearView()
    }
}
