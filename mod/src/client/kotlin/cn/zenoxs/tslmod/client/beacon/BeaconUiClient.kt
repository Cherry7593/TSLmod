package cn.zenoxs.tslmod.client.beacon

import cn.zenoxs.tslmod.beacon.BeaconPacket
import cn.zenoxs.tslmod.beacon.BeaconSession
import cn.zenoxs.tslmod.beacon.BeaconUiCodec
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry
//? if >=26.1 {
import net.fabricmc.fabric.api.client.networking.v1.ServerboundPlayChannelEvents as ChannelEvents
//?} else {
/*import net.fabricmc.fabric.api.client.networking.v1.C2SPlayChannelEvents as ChannelEvents
*///?}
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.resources.Identifier

private class BeaconPayload(val bytes: ByteArray) : CustomPacketPayload {
    override fun type() = TYPE
    companion object {
        val TYPE = CustomPacketPayload.Type<BeaconPayload>(Identifier.parse(BeaconUiCodec.CHANNEL))
        val CODEC: StreamCodec<RegistryFriendlyByteBuf, BeaconPayload> = StreamCodec.of(
            { buf, packet -> buf.writeBytes(packet.bytes) },
            { buf ->
                val size = buf.readableBytes()
                val bytes = if (size <= BeaconUiCodec.MAX_IN) ByteArray(size).also(buf::readBytes) else {
                    buf.skipBytes(size)
                    byteArrayOf()
                }
                BeaconPayload(bytes)
            },
        )
    }
}

/**
 * `tsl:beacon_ui` v1 客户端：仅在服务端 REGISTER 宣告该频道后发送 `hello`，绝不盲发。
 * 断线或 UNREGISTER 时关闭打开中的信标工作台并清除 3D 预览。
 */
object BeaconUiClient {
    private val session = BeaconSession<ClientPacketListener>()

    fun install(version: String) {
        //? if >=26.1 {
        PayloadTypeRegistry.clientboundPlay().register(BeaconPayload.TYPE, BeaconPayload.CODEC)
        PayloadTypeRegistry.serverboundPlay().register(BeaconPayload.TYPE, BeaconPayload.CODEC)
        //?} else {
        /*PayloadTypeRegistry.playS2C().register(BeaconPayload.TYPE, BeaconPayload.CODEC)
        PayloadTypeRegistry.playC2S().register(BeaconPayload.TYPE, BeaconPayload.CODEC)
        *///?}
        // Fabric 在客户端主线程调用 play 接收器；旧连接的回包一律丢弃。
        ClientPlayNetworking.registerGlobalReceiver(BeaconPayload.TYPE) { payload, ctx ->
            if (session.receivingFrom(ctx.client().connection)) BeaconUiCodec.decode(payload.bytes)?.let(::handle)
        }
        fun hello(): Boolean {
            val bytes = BeaconUiCodec.hello(version) ?: return false
            if (!ClientPlayNetworking.canSend(BeaconPayload.TYPE)) return false
            ClientPlayNetworking.send(BeaconPayload(bytes))
            return true
        }
        ClientPlayConnectionEvents.JOIN.register { handler, _, _ -> session.join(handler, ::hello) }
        // Paper 可能在 JOIN 之后才宣告频道。
        ChannelEvents.REGISTER.register { handler, _, client, ids ->
            if (BeaconPayload.TYPE.id() in ids) client.execute { session.register(handler, ::hello) }
        }
        ChannelEvents.UNREGISTER.register { handler, _, client, ids ->
            if (BeaconPayload.TYPE.id() in ids) client.execute { if (session.unregister(handler)) cleanup() }
        }
        ClientPlayConnectionEvents.DISCONNECT.register { handler, client ->
            client.execute { if (session.disconnect(handler)) cleanup() }
        }
    }

    private fun handle(packet: BeaconPacket) {
        when (packet) {
            is BeaconPacket.HelloAck -> session.acknowledge(packet.protocolVersion)
            is BeaconPacket.Snapshot -> {
                BeaconWorkbenchScreen.onSnapshot(packet)
                BeaconBoundaryRenderer.onSnapshot(packet)
            }
            // 只有服务端主动关掉打开中的界面（例如信标被破坏）才提示并关闭该信标的 3D 预览；
            // 对客户端自己发出的 close 的回应不动预览，保证“关掉界面走动核对范围”可用。
            is BeaconPacket.Close -> if (BeaconWorkbenchScreen.closeFromServer(packet.sessionId)) {
                packet.reason?.takeIf { it.isNotBlank() }?.let { BeaconMc.overlay(Minecraft.getInstance(), it) }
                BeaconBoundaryRenderer.onClose(packet.sessionId)
            }
        }
    }

    private fun cleanup() {
        BeaconWorkbenchScreen.closeAll()
        BeaconBoundaryRenderer.reset()
    }

    /**
     * 发送一条 C2S 请求；频道未宣告、会话不属于当前连接或超出 8 包/秒时返回 false。
     * [force] 用于 `close`：即使刚连点过按钮也要让服务端结束会话。
     */
    internal fun send(bytes: ByteArray?, force: Boolean = false): Boolean {
        val connection = Minecraft.getInstance().connection
        if (bytes == null || !session.receivingFrom(connection) || !ClientPlayNetworking.canSend(BeaconPayload.TYPE)) return false
        if (!session.budget.admit(System.nanoTime()) && !force) return false
        return try {
            ClientPlayNetworking.send(BeaconPayload(bytes))
            true
        } catch (_: IllegalStateException) {
            false // 连接正在关闭（例如断线时界面被顺替）。
        }
    }
}
