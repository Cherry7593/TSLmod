package cn.zenoxs.tslmod.xaero

import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class XaeroSyncCodecTest {
    private fun decode(json: String) = XaeroSyncCodec.decode(json.encodeToByteArray())

    private val valid = """{"v":1,"type":"config","enabled":true,"serverId":"tsl_main","baseUrl":"https://map.zenoxs.cn/xaero","defaultRadius":2,"dimensions":{"minecraft:overworld":"overworld","minecraft:the_nether":"the_nether"}}"""

    @Test
    fun `hello matches the wire contract`() {
        val json = JsonParser.parseString(XaeroSyncCodec.hello("0.3.0+mc26.3", true)!!.decodeToString()).asJsonObject
        assertEquals(1, json["v"].asInt)
        assertEquals("hello", json["type"].asString)
        assertEquals("0.3.0+mc26.3", json["modVersion"].asString)
        assertEquals(true, json["xaeroInstalled"].asBoolean)
        assertEquals(4, json.size())
        assertNull(XaeroSyncCodec.hello("", false))
        assertNull(XaeroSyncCodec.hello("a\nb", false))
        assertNull(XaeroSyncCodec.hello("x".repeat(65), false))
    }

    @Test
    fun `decodes enabled config`() {
        val packet = decode(valid) as XaeroSyncPacket.Config
        assertEquals("tsl_main", packet.serverId)
        assertEquals("https://map.zenoxs.cn/xaero", packet.baseUrl)
        assertEquals(2, packet.defaultRadius)
        assertEquals(mapOf("minecraft:overworld" to "overworld", "minecraft:the_nether" to "the_nether"), packet.dimensions)
    }

    @Test
    fun `decodes disabled config`() {
        assertEquals(XaeroSyncPacket.Disabled, decode("""{"v":1,"type":"config","enabled":false}"""))
        assertEquals(XaeroSyncPacket.Disabled, decode("""{"v":1,"type":"config","enabled":false,"serverId":"x"}"""))
        assertNull(decode("""{"v":1,"type":"config","enabled":false,"extra":1}"""))
    }

    @Test
    fun `rejects malformed envelopes`() {
        val bad = listOf(
            "", "{", "[]", "null",
            "\uFEFF$valid",
            valid.replace("\"v\":1", "\"v\":2"),
            valid.replace("\"v\":1", "\"v\":1.0"),
            valid.replace("\"type\":\"config\"", "\"type\":\"hello\""),
            valid.replace("\"enabled\":true", "\"enabled\":\"true\""),
            valid.replace("{\"v\":1,", "{\"v\":1,\"v\":1,"),
            valid.replace("\"defaultRadius\":2", "\"defaultRadius\":2,\"extra\":true"),
            valid.replace(",\"defaultRadius\":2", ""),
            valid.replace("\"defaultRadius\":2", "\"defaultRadius\":7"),
            valid.replace("\"defaultRadius\":2", "\"defaultRadius\":-1"),
        )
        bad.forEach { assertNull(decode(it), it) }
        assertNull(XaeroSyncCodec.decode(ByteArray(XaeroSyncCodec.MAX_IN + 1) { ' '.code.toByte() }))
        assertNull(XaeroSyncCodec.decode(byteArrayOf(0xc3.toByte(), 0x28)))
    }

    @Test
    fun `server id and dimension names block path traversal`() {
        for (id in listOf("../x", "TSL", "a/b", "a.b", "", "x".repeat(33), "a b", "a\\b")) {
            assertNull(decode(valid.replace("\"tsl_main\"", JsonPrimitive(id).toString())), id)
        }
        for (dim in listOf("..", "../overworld", "over/world", "Overworld", "", "a%2e")) {
            assertNull(decode(valid.replace("\"overworld\"", "\"$dim\"")), dim)
        }
        for (key in listOf("overworld", "minecraft:../x", "Minecraft:overworld", "minecraft:")) {
            assertNull(decode(valid.replace("\"minecraft:overworld\"", "\"$key\"")), key)
        }
    }

    @Test
    fun `base url accepts https and loopback http only`() {
        assertEquals("https://map.zenoxs.cn/xaero", XaeroSyncCodec.normalizeBaseUrl("https://map.zenoxs.cn/xaero/"))
        assertEquals("https://map.zenoxs.cn", XaeroSyncCodec.normalizeBaseUrl("HTTPS://MAP.zenoxs.cn"))
        assertEquals("http://127.0.0.1:8080/xaero", XaeroSyncCodec.normalizeBaseUrl("http://127.0.0.1:8080/xaero"))
        assertEquals("http://localhost/x", XaeroSyncCodec.normalizeBaseUrl("http://localhost/x"))
        val rejected = listOf(
            "http://map.zenoxs.cn/xaero", "ftp://map.zenoxs.cn", "file:///etc/passwd", "javascript:alert(1)",
            "https://user@map.zenoxs.cn", "https://map.zenoxs.cn/x?y=1", "https://map.zenoxs.cn/x#f",
            "https://map.zenoxs.cn/../x", "https://map.zenoxs.cn/a/./b", "https://map.zenoxs.cn/a%2e%2e",
            "https:///nohost", "map.zenoxs.cn", "https://map.zenoxs.cn/a b", "http://127.0.0.2/",
        )
        rejected.forEach { assertNull(XaeroSyncCodec.normalizeBaseUrl(it), it) }
        assertNull(decode(valid.replace("https://map.zenoxs.cn/xaero", "http://map.zenoxs.cn/xaero")))
    }

    @Test
    fun `urls are built from validated parts only`() {
        assertEquals("https://h/x/overworld/buckets/-1_6.json", XaeroSyncCodec.bucketUrl("https://h/x", "overworld", RegionPos(-1, 6)))
        assertEquals("https://h/x/overworld/regions/107_-3.zip", XaeroSyncCodec.regionUrl("https://h/x", "overworld", RegionPos(107, -3)))
        assertThrows(IllegalArgumentException::class.java) { XaeroSyncCodec.regionUrl("https://h", "../x", RegionPos(0, 0)) }
    }
}
