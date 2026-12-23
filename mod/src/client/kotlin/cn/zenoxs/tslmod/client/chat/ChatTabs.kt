package cn.zenoxs.tslmod.client.chat

import cn.zenoxs.tslmod.client.TslModClient
import cn.zenoxs.tslmod.client.mixin.chat.ChatScreenAccessor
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
    /** 已显示的频道行刚配对到原版消息，等 tick 末再刷新：此刻还在原版 addMessage 里，重建会打乱其他 Mod 的入队状态。 */
    private var mirrorsChanged = false
    private val session = ChatSession<ClientPacketListener>(::hasDraft) {
        ChatTabUi.closePopup()
        passthrough.reset()
        ChatTabView.reset()
    }
    val state get() = session.state

    /** 已确认的系统透传行，最旧在前；只在公共频道分栏里混排。 */
    val systemLines: List<ChatPassthrough.Item<GuiMessage>> get() = passthrough.items

    /** 频道消息对应的原版消息（已含其他 Mod 的改写）；没有时显示协议原文。 */
    fun mirror(messageId: String): GuiMessage? = passthrough.mirror(messageId)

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
                        systemChanged = passthrough.channelMessage(packet.line.messageId, ChatTabView.plainText(packet.line),
                            packet.line.timestamp, monotonicMillis(), System.currentTimeMillis())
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
            flushed.forEach { ChatTabView.arrived(it.id) }
            val changed = mirrorsChanged || (flushed.isNotEmpty() && ChatHudPolicy.includesSystemLines(state.selected))
            mirrorsChanged = false
            if (changed && (chatOpen() || hudFollows())) ChatTabView.refresh()
        }
    }

    /**
     * ChatComponentTabMixin 在任何 ChatComponent 入队时调用；只处理原版实例，分栏实例自己的入队忽略（防递归）。
     * 不改变原版消息、日志或旁白。
     */
    @JvmStatic
    fun onVanillaMessage(chat: ChatComponent, message: GuiMessage) {
        if (!state.ready || !ChatTabView.isVanilla(chat)) return
        val text = ChatTabView.plainText(message.content()) ?: return
        if (passthrough.vanillaMessage(text, message, monotonicMillis(), System.currentTimeMillis())) mirrorsChanged = true
    }

    /** 原版按签名删除玩家消息（举报/撤回）：同步撤掉透传副本，借用它的频道行退回协议原文。 */
    @JvmStatic
    fun onVanillaDelete(chat: ChatComponent, signature: MessageSignature) {
        if (!state.ready || !ChatTabView.isVanilla(chat)) return
        if (passthrough.retract { it.signature() == signature } && (chatOpen() || hudFollows())) ChatTabView.refresh()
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

    private fun chatScreen(): ChatScreen? {
        val mc = Minecraft.getInstance()
        //? if >=26.2 {
        val screen = mc.gui.screen()
        //?} else {
        /*val screen = mc.screen
        *///?}
        return screen?.takeIf { it.javaClass == ChatScreen::class.java } as? ChatScreen
    }

    fun chatOpen() = chatScreen() != null

    private fun hasDraft(): Boolean {
        if (!TslModClient.config.chat.tabsEnabled) return false
        val screen = chatScreen() as? ChatScreenAccessor ?: return false
        val text = screen.`tslmod$input`()?.value?.trimStart() ?: return false
        return text.isNotEmpty() && !text.startsWith('/')
    }

    fun refreshOnline() {
        if (state.ready) send(ChatCodec.requestOnline(), online = true)
    }

    fun closeContact(name: String) {
        state.closeContact(name)
        ChatTabView.refresh()
    }

    fun select(id: String) {
        state.click(id,
            sendSwitch = { channel, peer, number -> send(ChatCodec.switchChannel(channel, peer, number)) },
            requestHistory = { channel -> send(ChatCodec.requestHistory(channel), history = true) },
        )
        ChatTabView.refresh()
    }

    fun mute(id: String) {
        val channel = state.channels.find { it.id == id } ?: return
        send(ChatCodec.toggleMute(id, !channel.muted)) // Wait for state; never optimistically flip.
    }

    private fun send(bytes: ByteArray?, history: Boolean = false, online: Boolean = false): Boolean {
        if (bytes == null) return false
        return try {
            if (!ClientPlayNetworking.canSend(ChannelPayload.TYPE) || !session.budget.admit(System.nanoTime(), history, online)) return false
            ClientPlayNetworking.send(ChannelPayload(bytes))
            true
        } catch (_: IllegalStateException) {
            // The play connection can disappear between the availability check and dispatch.
            false
        }
    }
}
