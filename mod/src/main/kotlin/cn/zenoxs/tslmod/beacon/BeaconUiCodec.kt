package cn.zenoxs.tslmod.beacon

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

/** 五种信标核心；`id` 是 `tsl:beacon_ui` v1 线上取值。 */
enum class CoreType(val id: String) {
    PEACE("peace"), FIRE("fire"), LIGHTNING("lightning"), SNOW("snow"), RAIN("rain");

    companion object {
        fun of(id: String): CoreType? = entries.firstOrNull { it.id == id }
    }
}

/** 相对信标所在区块的偏移（单位：区块）。 */
data class ChunkOffset(val dx: Int, val dz: Int) : Comparable<ChunkOffset> {
    override fun compareTo(other: ChunkOffset) = compareValuesBy(this, other, ChunkOffset::dx, ChunkOffset::dz)
    fun within(radius: Int) = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dz)) <= radius
}

enum class NoticeKind { NONE, INFO, SUCCESS, WARNING, ERROR;
    companion object {
        /** 未知种类按普通信息显示，不让服务端新增的提示种类拖垮整包。 */
        fun of(id: String): NoticeKind = when (id) {
            "none" -> NONE
            "success", "ok" -> SUCCESS
            "warn", "warning" -> WARNING
            "error", "danger", "fail", "failure" -> ERROR
            else -> INFO
        }
    }
}

data class BeaconCore(val type: CoreType, val name: String, val description: String, val installed: Boolean, val inventoryCount: Int)

sealed interface BeaconPacket {
    data class HelloAck(val protocolVersion: Int) : BeaconPacket

    data class Snapshot(
        val open: Boolean,
        val sessionId: String,
        val worldName: String,
        val beaconX: Int,
        val beaconY: Int,
        val beaconZ: Int,
        val beaconChunkX: Int,
        val beaconChunkZ: Int,
        val bound: Boolean,
        val beaconId: String?,
        val ownerName: String?,
        val active: Boolean,
        val tier: Int,
        val primaryEffect: String?,
        val maxDistanceChunks: Int,
        val maxSelectedChunks: Int,
        val defaultRadiusChunks: Int,
        val cores: List<BeaconCore>,
        val selectedOffsets: Set<ChunkOffset>,
        val notice: String?,
        val noticeKind: NoticeKind,
    ) : BeaconPacket {
        /** 同一座信标（跨会话）的身份：世界名 + 方块坐标。 */
        val beaconKey get() = "$worldName@$beaconX,$beaconY,$beaconZ"
    }

    data class Close(val sessionId: String, val reason: String?) : BeaconPacket
}

/**
 * `tsl:beacon_ui` v1 的 UTF-8 JSON 编解码。与 [cn.zenoxs.tslmod.chat.ChatCodec] 同级严格：
 * 拒 BOM、拒重复键、拒未知键、嵌套深度不超过 4、`v` 必须为整数 1。
 */
object BeaconUiCodec {
    const val CHANNEL = "tsl:beacon_ui"
    const val MAX_OUT = 8192
    const val MAX_IN = 24576
    /** 25×25 全景网格的半径；协议里所有偏移都必须落在其中。 */
    const val GRID_RADIUS = 12
    const val GRID_SIZE = GRID_RADIUS * 2 + 1
    private const val MAX_DEPTH = 4

    private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val noticeKind = Regex("[a-z][a-z_]{0,23}")

    fun validSession(id: String) = uuid.matches(id)

    // ---- C2S ----------------------------------------------------------------------------------------

    fun hello(version: String): ByteArray? {
        if (version.length !in 1..64 || version.isBlank() || version.any(Char::isISOControl) || !validUnicode(version)) return null
        return request("hello") { addProperty("modVersion", version) }
    }

    fun installCore(sessionId: String, core: CoreType) = session("install_core", sessionId) { addProperty("coreType", core.id) }
    fun removeCore(sessionId: String, core: CoreType) = session("remove_core", sessionId) { addProperty("coreType", core.id) }
    fun uninstallAll(sessionId: String) = session("uninstall_all", sessionId) {}
    fun fallbackVanilla(sessionId: String) = session("fallback_vanilla", sessionId) {}
    fun close(sessionId: String) = session("close", sessionId) {}

    /** 偏移按 (dx, dz) 排序输出，便于服务端与日志比对；越界或超出网格直接拒绝编码。 */
    fun saveChunks(sessionId: String, offsets: Collection<ChunkOffset>): ByteArray? {
        val sorted = offsets.toSortedSet()
        if (sorted.size != offsets.size || sorted.any { !it.within(GRID_RADIUS) }) return null
        return session("save_chunks", sessionId) {
            add("offsets", JsonArray().apply { sorted.forEach { add(JsonArray().apply { add(it.dx); add(it.dz) }) } })
        }
    }

    private fun session(type: String, sessionId: String, fields: JsonObject.() -> Unit): ByteArray? {
        if (!validSession(sessionId)) return null
        return request(type) { addProperty("sessionId", sessionId); fields() }
    }

    private fun request(type: String, fields: JsonObject.() -> Unit) = JsonObject().apply {
        addProperty("v", 1); addProperty("type", type); fields()
    }.toString().encodeToByteArray().takeIf { it.size <= MAX_OUT }

    // ---- S2C ----------------------------------------------------------------------------------------

    fun decode(bytes: ByteArray): BeaconPacket? {
        if (bytes.size !in 1..MAX_IN) return null
        return try {
            val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            if (text.startsWith('\uFEFF')) return null
            JsonReader(StringReader(text)).use { reader ->
                reader.strictness = Strictness.STRICT
                val root = readValue(reader, 0) as? JsonObject ?: return null
                if (reader.peek() != JsonToken.END_DOCUMENT || root.number("v") != 1L) return null
                when (root.string("type")) {
                    "hello_ack" -> {
                        root.keys(required = setOf("v", "type", "protocolVersion"))
                        BeaconPacket.HelloAck(root.int("protocolVersion", 1..Int.MAX_VALUE))
                    }
                    "close" -> {
                        root.keys(required = setOf("v", "type", "sessionId"), optional = setOf("reason"))
                        BeaconPacket.Close(root.session(), root.nullableText("reason", 256))
                    }
                    "snapshot" -> snapshot(root)
                    else -> null
                }
            }
        } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null } catch (_: IllegalStateException) { null }
    }

    private val snapshotRequired = setOf(
        "v", "type", "open", "sessionId", "worldName", "beaconX", "beaconY", "beaconZ", "beaconChunkX", "beaconChunkZ",
        "bound", "active", "tier", "maxDistanceChunks", "maxSelectedChunks", "defaultRadiusChunks", "cores", "selectedOffsets",
    )
    // 允许为 null 的字段：服务端若省略 null 值也视为 null，但仍拒绝任何未知键。
    private val snapshotNullable = setOf("beaconId", "ownerName", "primaryEffect", "notice", "noticeKind")

    private fun snapshot(root: JsonObject): BeaconPacket.Snapshot {
        root.keys(snapshotRequired, snapshotNullable)
        val x = root.int("beaconX"); val y = root.int("beaconY"); val z = root.int("beaconZ")
        val chunkX = root.int("beaconChunkX"); val chunkZ = root.int("beaconChunkZ")
        require(chunkX == Math.floorDiv(x, 16) && chunkZ == Math.floorDiv(z, 16))
        val maxDistance = root.int("maxDistanceChunks", 0..GRID_RADIUS)
        val cores = root.rows("cores").map {
            it.keys(setOf("id", "name", "description", "installed", "inventoryCount"))
            BeaconCore(CoreType.of(it.string("id")) ?: invalid(), it.text("name", 32).also { name -> require(name.isNotBlank()) },
                it.text("description", 160), it.bool("installed"), it.int("inventoryCount", 0..Int.MAX_VALUE))
        }
        require(cores.size <= CoreType.entries.size && cores.distinctBy(BeaconCore::type).size == cores.size)
        val offsets = (root["selectedOffsets"] as? JsonArray ?: invalid()).map { pair ->
            require(pair is JsonArray && pair.size() == 2)
            ChunkOffset(pair[0].intValue(), pair[1].intValue()).also { require(it.within(maxDistance)) }
        }
        val selected = offsets.toSet()
        require(selected.size == offsets.size)
        return BeaconPacket.Snapshot(
            open = root.bool("open"),
            sessionId = root.session(),
            worldName = root.string("worldName").also { require(it.length in 1..128 && it.isNotBlank() && it.none(Char::isISOControl)) },
            beaconX = x, beaconY = y, beaconZ = z, beaconChunkX = chunkX, beaconChunkZ = chunkZ,
            bound = root.bool("bound"),
            beaconId = root.nullable("beaconId")?.let { root.string("beaconId").also { id -> require(validSession(id)) } },
            ownerName = root.nullableText("ownerName", 32),
            active = root.bool("active"),
            tier = root.int("tier", 0..4),
            primaryEffect = root.nullableText("primaryEffect", 96),
            maxDistanceChunks = maxDistance,
            maxSelectedChunks = root.int("maxSelectedChunks", 0..BeaconUiCodec.GRID_SIZE * BeaconUiCodec.GRID_SIZE),
            defaultRadiusChunks = root.int("defaultRadiusChunks", 0..maxDistance),
            cores = cores,
            selectedOffsets = selected,
            notice = root.nullableText("notice", 256)?.takeIf { it.isNotBlank() },
            noticeKind = root.nullable("noticeKind")?.let { NoticeKind.of(root.string("noticeKind").also { k -> require(noticeKind.matches(k)) }) } ?: NoticeKind.NONE,
        )
    }

    private fun invalid(): Nothing = throw IllegalArgumentException("Invalid beacon packet")
    private fun validUnicode(s: String) = s.codePoints().noneMatch { it in 0xD800..0xDFFF }

    // JsonParser 会悄悄覆盖重复键，这里手写浅层读取以拒绝它们。
    private fun readValue(r: JsonReader, depth: Int): JsonElement {
        require(depth <= MAX_DEPTH)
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

    private fun JsonObject.keys(required: Set<String>, optional: Set<String> = emptySet()) {
        val present = keySet()
        require(present.containsAll(required) && (required + optional).containsAll(present))
    }
    private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.asString ?: invalid()
    private fun JsonObject.bool(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean ?: invalid()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isNumber }?.asLong ?: invalid()
    private fun JsonObject.int(key: String, range: IntRange = Int.MIN_VALUE..Int.MAX_VALUE): Int =
        number(key).also { require(it in range.first.toLong()..range.last.toLong()) }.toInt()
    private fun JsonElement.intValue(): Int {
        val p = this as? JsonPrimitive ?: invalid()
        require(p.isNumber)
        val n = p.asLong
        require(n in Int.MIN_VALUE..Int.MAX_VALUE)
        return n.toInt()
    }
    private fun JsonObject.session() = string("sessionId").also { require(validSession(it)) }
    /** 返回 null 表示字段缺省或为 JSON null。 */
    private fun JsonObject.nullable(key: String): JsonElement? = get(key)?.takeUnless { it.isJsonNull }
    /** 展示文本：长度受限；控制字符替换为空格，不因一个换行丢弃整包。 */
    private fun JsonObject.text(key: String, max: Int) = string(key).also { require(it.length <= max) }
        .map { if (it.isISOControl()) ' ' else it }.joinToString("")
    private fun JsonObject.nullableText(key: String, max: Int) = nullable(key)?.let { text(key, max) }
    private fun JsonObject.rows(key: String) = (get(key) as? JsonArray ?: invalid()).map { it as? JsonObject ?: invalid() }
}
