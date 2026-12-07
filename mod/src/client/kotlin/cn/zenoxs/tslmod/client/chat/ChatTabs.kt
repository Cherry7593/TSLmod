package cn.zenoxs.tslmod.client.chat

import cn.zenoxs.tslmod.client.TslModClient
import cn.zenoxs.tslmod.chat.PmPopup
import cn.zenoxs.tslmod.chat.ChatCodec
import cn.zenoxs.tslmod.chat.ChatSession
import cn.zenoxs.tslmod.chat.Packet
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry
//? if >=26.1 {
import net.fabricmc.fabric.api.client.networking.v1.ServerboundPlayChannelEvents as ChannelEvents
//?} else {
/*import net.fabricmc.fabric.api.client.networking.v1.C2SPlayChannelEvents as ChannelEvents
*///?}
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier

private class ChannelPayload(val bytes: ByteArray) : CustomPacketPayload {
    override fun type() = TYPE
    companion object {
        val TYPE = CustomPacketPayload.Type<ChannelPayload>(Identifier.parse("tsl:chat_channel"))
        val CODEC: StreamCodec<RegistryFriendlyByteBuf, ChannelPayload> = StreamCodec.of(
            { buf, packet -> buf.writeBytes(packet.bytes) },
            { buf ->
                val size = buf.readableBytes()
                val bytes = if (size <= ChatCodec.MAX_IN) ByteArray(size).also(buf::readBytes) else {
                    buf.skipBytes(size)
                    byteArrayOf()
                }
                ChannelPayload(bytes)
            },
        )
    }
}

object ChatTabs {
    private val session = ChatSession<ClientPacketListener> {
        ChatTabUi.closePopup()
        ChatTabView.reset()
    }
    val state get() = session.state

    fun install(version: String) {
        //? if >=26.1 {
        PayloadTypeRegistry.clientboundPlay().register(ChannelPayload.TYPE, ChannelPayload.CODEC)
        PayloadTypeRegistry.serverboundPlay().register(ChannelPayload.TYPE, ChannelPayload.CODEC)
        //?} else {
        /*PayloadTypeRegistry.playS2C().register(ChannelPayload.TYPE, ChannelPayload.CODEC)
        PayloadTypeRegistry.playC2S().register(ChannelPayload.TYPE, ChannelPayload.CODEC)
        *///?}
        // Fabric invokes play receivers on the client thread. Don't apply an old connection's reply.
        ClientPlayNetworking.registerGlobalReceiver(ChannelPayload.TYPE) { payload, ctx ->
            if (session.receivingFrom(ctx.client().connection)) {
                val packet = ChatCodec.decode(payload.bytes)
                if (packet == null) state.discardPartial() else {
                    val browsing = TslModClient.config.chat.tabsEnabled && chatOpen()
                    session.accept(packet, browsing, ctx.client().user.name, ChatTabView::plainText, ::refreshOnline)
                    if (packet is Packet.State && state.channels.none { it.id == "pm" }) ChatTabUi.closePmPopup()
                    if (browsing) ChatTabView.refresh()
                }
            }
        }
        fun hello() = send(ChatCodec.hello(version))
        ClientPlayConnectionEvents.JOIN.register { handler, _, _ -> session.join(handler, ::hello) }
        // Paper may advertise REGISTER after JOIN. Never send blind probes to other servers.
        ChannelEvents.REGISTER.register { handler, _, client, ids ->
            if (ChannelPayload.TYPE.id() in ids) client.execute { session.register(handler, ::hello) }
        }
        ChannelEvents.UNREGISTER.register { handler, _, client, ids ->
            if (ChannelPayload.TYPE.id() in ids) client.execute {
                if (session.receivingFrom(handler)) ChatTabUi.closePopup()
                session.unregister(handler)
            }
        }
        ClientPlayConnectionEvents.DISCONNECT.register { handler, _ -> session.disconnect(handler) }
    }

    fun chatOpen(): Boolean {
        val mc = Minecraft.getInstance()
        //? if >=26.2 {
        return mc.gui.screen()?.javaClass == ChatScreen::class.java
        //?} else {
        /*return mc.screen?.javaClass == ChatScreen::class.java
        *///?}
    }

    fun refreshOnline() {
        if (state.ready) send(ChatCodec.requestOnline(), online = true)
    }

    fun closeContact(name: String) {
        state.closeContact(name)
        ChatTabView.refresh()
    }

    fun select(id: String) {
        if (!state.ready) return
        val target = id.takeIf { it.startsWith("pm:") }?.substringAfter(':')
        if (target != null && !ChatCodec.validPlayer(target)) return
        val refresh = id == state.selected
        state.select(id)
        ChatTabView.refresh()
        if (id == "pm" || id == "all") return // Both are browse-only views.
        if (target != null) {
            if (state.selected.equals(id, ignoreCase = true) && state.isOnline(target) != false &&
                state.channels.any { it.id == "pm" && it.canSpeak } && send(ChatCodec.switchChannel("pm", target))) state.switchSent(id)
            return // Peer views never request channel history.
        }
        val channel = state.channels.find { it.id == id } ?: return
        // Always send the latest click, even if it matches the last ACK: a different switch
        // may already be in flight. Only a subsequent state can confirm the speaking target.
        if (channel.canSpeak && send(ChatCodec.switchChannel(id))) state.switchSent(id)
        // Initial history is pushed by the server. Only an explicit re-click requests a refresh.
        if (refresh && !channel.muted) send(ChatCodec.requestHistory(id), history = true)
    }

    fun mute(id: String) {
        val channel = state.channels.find { it.id == id } ?: return
        send(ChatCodec.toggleMute(id, !channel.muted)) // Wait for state; never optimistically flip.
    }

    private fun send(bytes: ByteArray?, history: Boolean = false, online: Boolean = false): Boolean {
        if (bytes == null || !ClientPlayNetworking.canSend(ChannelPayload.TYPE) || !session.budget.admit(System.nanoTime(), history, online)) return false
        ClientPlayNetworking.send(ChannelPayload(bytes))
        return true
    }
}
