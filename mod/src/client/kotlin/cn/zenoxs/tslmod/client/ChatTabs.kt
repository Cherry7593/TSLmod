package cn.zenoxs.tslmod.client

import cn.zenoxs.tslmod.chat.ChatCodec
import cn.zenoxs.tslmod.chat.ChatState
import cn.zenoxs.tslmod.chat.SendBudget
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry
//? if >=26.1 {
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents
import net.fabricmc.fabric.api.client.networking.v1.ServerboundPlayChannelEvents as ChannelEvents
//?} else {
/*import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientWorldEvents
import net.fabricmc.fabric.api.client.networking.v1.C2SPlayChannelEvents as ChannelEvents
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
    val state = ChatState()
    private var connection: ClientPacketListener? = null
    private var greeted = false
    private var budget = SendBudget()

    fun install(version: String) {
        //? if >=26.1 {
        PayloadTypeRegistry.clientboundPlay().register(ChannelPayload.TYPE, ChannelPayload.CODEC)
        PayloadTypeRegistry.serverboundPlay().register(ChannelPayload.TYPE, ChannelPayload.CODEC)
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register { _, _ -> clearWorld() }
        //?} else {
        /*PayloadTypeRegistry.playS2C().register(ChannelPayload.TYPE, ChannelPayload.CODEC)
        PayloadTypeRegistry.playC2S().register(ChannelPayload.TYPE, ChannelPayload.CODEC)
        ClientWorldEvents.AFTER_CLIENT_WORLD_CHANGE.register { _, _ -> clearWorld() }
        *///?}
        // Fabric invokes play receivers on the client thread. Don't apply an old connection's reply.
        ClientPlayNetworking.registerGlobalReceiver(ChannelPayload.TYPE) { payload, ctx ->
            if (greeted && ctx.client().connection === connection) {
                val packet = ChatCodec.decode(payload.bytes)
                if (packet == null) state.discardPartial() else {
                    state.accept(packet, browsing = chatOpen())
                    if (chatOpen()) ChatTabView.refresh()
                }
            }
        }
        fun hello() {
            if (!greeted && connection != null) greeted = send(ChatCodec.hello(version))
        }
        ClientPlayConnectionEvents.JOIN.register { handler, _, _ ->
            reset(handler)
            hello()
        }
        // Paper may advertise REGISTER after JOIN. Never send blind probes to other servers.
        ChannelEvents.REGISTER.register { handler, _, client, ids ->
            if (ChannelPayload.TYPE.id() in ids) client.execute { if (connection === handler) hello() }
        }
        ChannelEvents.UNREGISTER.register { handler, _, client, ids ->
            if (ChannelPayload.TYPE.id() in ids) client.execute { if (connection === handler) reset(handler) }
        }
        ClientPlayConnectionEvents.DISCONNECT.register { handler, _ -> if (handler === connection) reset(null) }
    }

    fun chatOpen(): Boolean {
        val mc = Minecraft.getInstance()
        //? if >=26.2 {
        return mc.gui.screen()?.javaClass == ChatScreen::class.java
        //?} else {
        /*return mc.screen?.javaClass == ChatScreen::class.java
        *///?}
    }

    private fun clearWorld() {
        // Same connection, new world: discard even the channel snapshot. v1 accepts only one
        // hello, so wait for a real state rather than replaying stale authority or changing mute.
        state.reset()
        ChatTabView.reset()
    }

    private fun reset(next: ClientPacketListener?) {
        clearWorld()
        connection = next
        greeted = false
        budget = SendBudget()
    }

    fun select(id: String) {
        if (!state.ready) return
        val refresh = id == state.selected
        state.select(id)
        ChatTabView.refresh()
        val channel = state.channels.find { it.id == id } ?: return // “全部”只改变查看范围。
        val target = if (id == "pm") state.pmTarget ?: state.recentPeer else null
        // Always send the latest click, even if it matches the last ACK: a different switch
        // may already be in flight. Only a subsequent state can confirm the speaking target.
        if (channel.canSpeak) send(ChatCodec.switchChannel(id, target))
        // Initial history is pushed by the server. Only an explicit re-click requests a refresh.
        if (refresh && !channel.muted) send(ChatCodec.requestHistory(id), history = true)
    }

    fun mute(id: String) {
        val channel = state.channels.find { it.id == id } ?: return
        send(ChatCodec.toggleMute(id, !channel.muted)) // Wait for state; never optimistically flip.
    }

    private fun send(bytes: ByteArray?, history: Boolean = false): Boolean {
        if (bytes == null || !ClientPlayNetworking.canSend(ChannelPayload.TYPE) || !budget.admit(System.nanoTime(), history)) return false
        ClientPlayNetworking.send(ChannelPayload(bytes))
        return true
    }
}
