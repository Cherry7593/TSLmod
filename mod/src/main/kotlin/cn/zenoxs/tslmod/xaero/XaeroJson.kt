package cn.zenoxs.tslmod.xaero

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

/**
 * 小地图同步用的严格 JSON 读取：拒 BOM、拒非法 UTF-8、拒重复键、限制嵌套深度，数字只收整数。
 * 任何不合规输入都返回 null，调用方无需捕获异常。
 */
internal object XaeroJson {
    fun parseObject(bytes: ByteArray, maxBytes: Int, maxDepth: Int): JsonObject? {
        if (bytes.size !in 1..maxBytes) return null
        return try {
            val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            if (text.startsWith('\uFEFF')) return null
            JsonReader(StringReader(text)).use { reader ->
                reader.strictness = Strictness.STRICT
                val root = readValue(reader, 0, maxDepth) as? JsonObject ?: return null
                if (reader.peek() != JsonToken.END_DOCUMENT) return null
                root
            }
        } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null } catch (_: IllegalStateException) { null }
    }

    private fun readValue(r: JsonReader, depth: Int, maxDepth: Int): JsonElement {
        require(depth <= maxDepth)
        return when (r.peek()) {
            JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                r.beginObject()
                while (r.hasNext()) { val key = r.nextName(); require(!has(key)); add(key, readValue(r, depth + 1, maxDepth)) }
                r.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                r.beginArray(); while (r.hasNext()) add(readValue(r, depth + 1, maxDepth)); r.endArray()
            }
            JsonToken.STRING -> JsonPrimitive(r.nextString().also { s -> require(s.codePoints().noneMatch { it in 0xD800..0xDFFF }) })
            JsonToken.NUMBER -> {
                val token = r.nextString()
                val number = requireNotNull(token.toLongOrNull())
                require(number.toString() == token)
                JsonPrimitive(number)
            }
            JsonToken.BOOLEAN -> JsonPrimitive(r.nextBoolean())
            JsonToken.NULL -> { r.nextNull(); JsonNull.INSTANCE }
            else -> throw IllegalArgumentException("unexpected token")
        }
    }

    fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.asString
    fun JsonObject.bool(key: String): Boolean? = (get(key) as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean
    fun JsonObject.long(key: String): Long? = (get(key) as? JsonPrimitive)?.takeIf { it.isNumber }?.asLong
    fun JsonObject.int(key: String): Int? = long(key)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
    fun JsonObject.hasOnly(required: Set<String>, optional: Set<String> = emptySet()): Boolean =
        keySet().containsAll(required) && (required + optional).containsAll(keySet())
}
