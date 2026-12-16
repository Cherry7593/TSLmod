package cn.zenoxs.tslmod.chat

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.StringReader
import java.nio.ByteBuffer

/** The component remains wire text; interpreting/rendering it belongs to the client. */
data class ChatLine(val messageId: String, val timestamp: Long, val senderName: String, val componentJson: String, val pmPeer: String? = null)
data class Channel(val id: String, val label: String, val color: String, val muted: Boolean, val canSpeak: Boolean)
sealed interface Packet {
    data class State(val activeChannel: String, val pmTarget: String?, val channels: List<Channel>, val first: Boolean, val last: Boolean, val switchId: Long? = null) : Packet
    data class OnlinePlayers(val players: List<String>, val first: Boolean, val last: Boolean) : Packet
    data class Message(val channel: String, val line: ChatLine) : Packet
    data class History(val channel: String, val messages: List<ChatLine>, val first: Boolean, val last: Boolean) : Packet
}

object ChatCodec {
    const val MAX_IN = 24576
    private val channelId = Regex("[a-z0-9][a-z0-9_-]{0,23}")
    private fun validChannel(id: String) = id != "all" && channelId.matches(id)
    private val player = Regex("[A-Za-z0-9_]{1,16}")

    fun validPlayer(name: String) = player.matches(name)
    fun requestOnline() = request("request_online") {}

    private const val CAPABILITY = "+single-public"

    /** v1 has a closed schema. Advertise the capability only in the chat hello, not in Fabric metadata. */
    fun hello(version: String): ByteArray? {
        if (version.length !in 1..64 || version.any(Char::isISOControl) || !validUnicode(version)) return null
        val base = version.removeSuffix(CAPABILITY).take(64 - CAPABILITY.length).dropLastWhile(Char::isHighSurrogate)
        if (base.isBlank()) return null
        return request("hello") { addProperty("modVersion", base + CAPABILITY) }
    }

    fun switchChannel(id: String, target: String? = null, switchId: Long? = null): ByteArray? {
        if (!validChannel(id) || (id == "pm") != (target != null) || (target != null && !player.matches(target))) return null
        if (switchId != null && switchId <= 0) return null
        return request("switch_channel") {
            addProperty("channel", id)
            target?.let { addProperty("pmTarget", it) }
            switchId?.let { addProperty("switchId", it) }
        }
    }

    fun toggleMute(id: String, muted: Boolean): ByteArray? = if (!validChannel(id) || id == "pm") null else
        request("toggle_mute") { addProperty("channel", id); addProperty("muted", muted) }

    fun requestHistory(id: String): ByteArray? = if (!validChannel(id) || id == "pm") null else
        request("request_history") { addProperty("channel", id); addProperty("limit", 30) }

    private fun request(type: String, fields: JsonObject.() -> Unit) = JsonObject().apply {
        addProperty("v", 1); addProperty("type", type); fields()
    }.toString().encodeToByteArray().takeIf { it.size <= 1024 }

    fun decode(bytes: ByteArray): Packet? {
        if (bytes.size !in 1..MAX_IN) return null
        return try {
            val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            if (text.startsWith('\uFEFF')) return null
            JsonReader(StringReader(text)).use { reader ->
                reader.strictness = Strictness.STRICT
                val root = readValue(reader, 0) as? JsonObject ?: return null
                if (reader.peek() != JsonToken.END_DOCUMENT || root.number("v") != 1L) return null
                when (root.string("type")) {
                    "state" -> {
                        // Older servers use the original closed schema. Only send numbered switches after opt-in.
                        val switchId = if (root.has("switchId")) root.number("switchId").also { require(it >= 0) } else null
                        val fields = setOf("v", "type", "activeChannel", "pmTarget", "channels", "first", "last")
                        require(root.keySet() == if (switchId == null) fields else fields + "switchId")
                        val active = root.id("activeChannel")
                        val target = if (root["pmTarget"].isJsonNull) null else root.player("pmTarget")
                        require((active == "pm") == (target != null))
                        val channels = root.rows("channels").map {
                            it.keys("id", "label", "color", "muted", "canSpeak")
                            Channel(it.id("id"), it.string("label"), it.string("color"), it.bool("muted"), it.bool("canSpeak"))
                        }
                        require(channels.distinctBy(Channel::id).size == channels.size)
                        Packet.State(active, target, channels, root.flag("first"), root.flag("last"), switchId)
                    }
                    "online_players" -> {
                        root.keys("v", "type", "players", "first", "last")
                        val players = (root["players"] as? JsonArray ?: invalid()).map {
                            require(it is JsonPrimitive && it.isString && validPlayer(it.asString))
                            it.asString
                        }
                        Packet.OnlinePlayers(players, root.bool("first"), root.bool("last"))
                    }
                    "message" -> {
                        val id = root.id("channel")
                        Packet.Message(id, root.line(id, envelope = true))
                    }
                    "history_batch" -> {
                        root.keys("v", "type", "channel", "messages", "first", "last")
                        val id = root.id("channel"); require(id != "pm")
                        Packet.History(id, root.rows("messages").map { it.line(id) }, root.flag("first"), root.flag("last"))
                    }
                    else -> null
                }
            }
        } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
    }

    private fun invalid(): Nothing = throw IllegalArgumentException("Invalid chat packet")
    private fun validUnicode(s: String) = s.codePoints().noneMatch { it in 0xD800..0xDFFF }

    // JsonParser silently replaces duplicate keys. Read the shallow v1 schema without losing them.
    private fun readValue(r: JsonReader, depth: Int): JsonElement {
        require(depth <= 3)
        return when (r.peek()) {
            JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                r.beginObject()
                while (r.hasNext()) { val key = r.nextName(); require(!has(key)); add(key, readValue(r, depth + 1)) }
                r.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                r.beginArray(); while (r.hasNext()) add(readValue(r, depth + 1)); r.endArray()
            }
            JsonToken.STRING -> JsonPrimitive(r.nextString().also { require(validUnicode(it)) })
            JsonToken.NUMBER -> {
                val token = r.nextString(); val number = token.toLongOrNull() ?: invalid()
                require(number.toString() == token); JsonPrimitive(number)
            }
            JsonToken.BOOLEAN -> JsonPrimitive(r.nextBoolean())
            JsonToken.NULL -> { r.nextNull(); JsonNull.INSTANCE }
            else -> invalid()
        }
    }

    private fun JsonObject.keys(vararg keys: String) = require(keySet() == keys.toSet())
    private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.asString ?: invalid()
    private fun JsonObject.bool(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean ?: invalid()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isNumber }?.asLong ?: invalid()
    private fun JsonObject.id(key: String) = string(key).also { require(validChannel(it)) }
    private fun JsonObject.player(key: String) = string(key).also { require(player.matches(it)) }
    private fun JsonObject.flag(key: String) = when (number(key)) { 0L -> false; 1L -> true; else -> invalid() }
    private fun JsonObject.rows(key: String) = (get(key) as? JsonArray ?: invalid()).map { it as? JsonObject ?: invalid() }
    private fun JsonObject.line(id: String, envelope: Boolean = false): ChatLine {
        val peer = if (has("pmPeer")) player("pmPeer").also { require(id == "pm") } else null
        val expected = setOf("messageId", "timestamp", "senderName", "componentJson") +
            (if (peer == null) emptySet() else setOf("pmPeer")) + (if (envelope) setOf("v", "type", "channel") else emptySet())
        require(keySet() == expected)
        return ChatLine(string("messageId").also { require(it.isNotBlank()) }, number("timestamp"), string("senderName"), string("componentJson"), peer)
    }
}
