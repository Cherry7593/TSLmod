package cn.zenoxs.tslmod.client.chat

import cn.zenoxs.tslmod.client.TslModClient
import cn.zenoxs.tslmod.chat.PmPopup
import cn.zenoxs.tslmod.chat.ChatCodec
import cn.zenoxs.tslmod.chat.ChatHudPolicy
import cn.zenoxs.tslmod.chat.ChatPassthrough
import cn.zenoxs.tslmod.chat.ChatSession
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.minecraft.client.gui.components.ChatComponent
import net.minecraft.network.chat.MessageSignature
//? if >=26.1 {
import net.minecraft.client.multiplayer.chat.GuiMessage
//?} else {
/*import net.minecraft.client.GuiMessage
*///?}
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
    /** 非频道系统/指令消息透传：只听原版 ChatComponent 的入队，按协议指纹去重。 */
    private val passthrough = ChatPassthrough<GuiMessage>()
    private val session = ChatSession<ClientPacketListener> {
        ChatTabUi.closePopup()
        passthrough.reset()
        ChatTabView.reset()
    }
    val state get() = session.state

    /** 已确认的系统透传行，最旧在前；只在具体频道分栏里混排，综合页签就是原版本身。 */
    val systemLines: List<ChatPassthrough.Item<GuiMessage>> get() = passthrough.items

    private fun monotonicMillis() = System.nanoTime() / 1_000_000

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
                    var systemChanged = false
                    if (packet is Packet.Message) {
                        // 记下首次实时到达的 tick；登记协议指纹，供原版镜像去重。
                        ChatTabView.arrived(packet.line.messageId)
                        // 返回 true：撤回了误透传副本，或首次校时重排了系统行。
                        systemChanged = passthrough.channelMessage(ChatTabView.plainText(packet.line), packet.line.timestamp,
                            monotonicMillis(), System.currentTimeMillis())
                    }
                    val browsing = browsing()
                    session.accept(packet, browsing, ctx.client().user.name, ChatTabView::plainText, ::refreshOnline)
                    if (packet is Packet.State && state.channels.none { it.id == "pm" }) ChatTabUi.closePmPopup()
                    if (browsing || systemChanged || hudFollows()) ChatTabView.refresh()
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
        // 待定缓冲到期仍未配对到协议包：确认为系统消息，立刻以实时 tick 显示在支持系统透传的当前分栏。
        ClientTickEvents.END_CLIENT_TICK.register { _ ->
            val flushed = passthrough.tick(monotonicMillis())
            if (flushed.isEmpty()) return@register
            flushed.forEach { ChatTabView.arrived(it.id) }
            if (ChatHudPolicy.includesSystemLines(state.selected) && (chatOpen() || hudFollows())) ChatTabView.refresh()
        }
    }

    /**
     * ChatComponentTabMixin 在任何 ChatComponent 入队时调用；只处理原版实例，分栏实例自己的入队忽略（防递归）。
     * 不改变原版消息、日志或旁白。
     */
    @JvmStatic
    fun onVanillaMessage(chat: ChatComponent, message: GuiMessage) {
        if (!state.ready || !ChatTabView.isVanilla(chat)) return
        val text = try { message.content().string } catch (_: RuntimeException) { return }
        passthrough.vanillaMessage(text, message, monotonicMillis(), System.currentTimeMillis())
    }

    /** 原版按签名删除玩家消息（举报/撤回）：同步撤掉透传副本，分栏不再保留已删除的原文。 */
    @JvmStatic
    fun onVanillaDelete(chat: ChatComponent, signature: MessageSignature) {
        if (!state.ready || !ChatTabView.isVanilla(chat)) return
        if (passthrough.retract { it.signature() == signature } &&
            ChatHudPolicy.includesSystemLines(state.selected) && (chatOpen() || hudFollows())) ChatTabView.refresh()
    }

    /** 合上聊天框时左下角是否改画当前分栏。 */
    fun hudFollows(): Boolean {
        val cfg = TslModClient.config.chat
        return ChatHudPolicy.follows(cfg.tabsEnabled, cfg.hudFollowsTab, state.ready, state.selected)
    }

    /** 玩家此刻直接看得到左下角的分栏（无任何界面、未按 F1）。 */
    fun hudReading(): Boolean {
        val mc = Minecraft.getInstance()
        //? if >=26.2 {
        return ChatHudPolicy.hudReading(hudFollows(), mc.gui.screen() != null, mc.gui.overlay() != null, mc.gui.hud.isHidden)
        //?} else {
        /*return ChatHudPolicy.hudReading(hudFollows(), mc.screen != null, mc.overlay != null, mc.options.hideGui)
        *///?}
    }

    /** 实时消息是否算“正在看”：匹配当前视图的消息不计未读、不计 @你。 */
    private fun browsing(): Boolean =
        ChatHudPolicy.browsing(TslModClient.config.chat.tabsEnabled, chatOpen(), hudReading())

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
