package cn.zenoxs.tslmod.beacon

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class BeaconUiCodecTest {
    private val sid = "0f8fad5b-d9cb-469f-a165-70867728950e"
    private val core = """{"id":"peace","name":"安宁核心","description":"阻止选定区块内自然生成敌对生物","installed":true,"inventoryCount":1}"""
    private val snapshot = """{"v":1,"type":"snapshot","open":true,"sessionId":"$sid","worldName":"world","beaconX":81,"beaconY":69,"beaconZ":60,""" +
        """"beaconChunkX":5,"beaconChunkZ":3,"bound":true,"beaconId":"7c9e6679-7425-40de-944b-e07fc1f90ae7","ownerName":"Forst0_0",""" +
        """"active":true,"tier":4,"primaryEffect":"minecraft:haste","maxDistanceChunks":12,"maxSelectedChunks":256,"defaultRadiusChunks":3,""" +
        """"cores":[$core],"selectedOffsets":[[0,0],[1,0]],"notice":null,"noticeKind":"none"}"""

    private fun decode(text: String) = BeaconUiCodec.decode(text.encodeToByteArray())

    @Test fun `server snapshot example decodes every field`() {
        val s = decode(snapshot) as BeaconPacket.Snapshot
        assertTrue(s.open); assertEquals(sid, s.sessionId); assertEquals("world", s.worldName)
        assertEquals(listOf(81, 69, 60, 5, 3), listOf(s.beaconX, s.beaconY, s.beaconZ, s.beaconChunkX, s.beaconChunkZ))
        assertTrue(s.bound); assertEquals("7c9e6679-7425-40de-944b-e07fc1f90ae7", s.beaconId); assertEquals("Forst0_0", s.ownerName)
        assertTrue(s.active); assertEquals(4, s.tier); assertEquals("minecraft:haste", s.primaryEffect)
        assertEquals(12, s.maxDistanceChunks); assertEquals(256, s.maxSelectedChunks); assertEquals(3, s.defaultRadiusChunks)
        assertEquals(listOf(BeaconCore(CoreType.PEACE, "安宁核心", "阻止选定区块内自然生成敌对生物", true, 1)), s.cores)
        assertEquals(setOf(ChunkOffset(0, 0), ChunkOffset(1, 0)), s.selectedOffsets)
        assertNull(s.notice); assertEquals(NoticeKind.NONE, s.noticeKind)
        assertEquals("world@81,69,60", s.beaconKey)
    }

    @Test fun `nullable fields accept null or omission and notice kinds map leniently`() {
        val unbound = snapshot.replace("\"beaconId\":\"7c9e6679-7425-40de-944b-e07fc1f90ae7\"", "\"beaconId\":null")
            .replace("\"ownerName\":\"Forst0_0\"", "\"ownerName\":null").replace("\"primaryEffect\":\"minecraft:haste\"", "\"primaryEffect\":null")
            .replace("\"bound\":true", "\"bound\":false").replace("[[0,0],[1,0]]", "[]")
        val s = decode(unbound) as BeaconPacket.Snapshot
        assertFalse(s.bound); assertNull(s.beaconId); assertNull(s.ownerName); assertNull(s.primaryEffect); assertTrue(s.selectedOffsets.isEmpty())
        val omitted = snapshot.replace(",\"notice\":null,\"noticeKind\":\"none\"", "").replace("\"beaconId\":\"7c9e6679-7425-40de-944b-e07fc1f90ae7\",", "")
        assertNull((decode(omitted) as BeaconPacket.Snapshot).beaconId)
        val warn = snapshot.replace("\"notice\":null,\"noticeKind\":\"none\"", "\"notice\":\"已保存\\n选区\",\"noticeKind\":\"warning\"")
        val w = decode(warn) as BeaconPacket.Snapshot
        assertEquals("已保存 选区", w.notice); assertEquals(NoticeKind.WARNING, w.noticeKind)
        assertEquals(NoticeKind.INFO, (decode(snapshot.replace("\"none\"", "\"brand_new\"")) as BeaconPacket.Snapshot).noticeKind)
        assertEquals(NoticeKind.ERROR, NoticeKind.of("error")); assertEquals(NoticeKind.SUCCESS, NoticeKind.of("success"))
    }

    @Test fun `hello ack and close decode`() {
        assertEquals(BeaconPacket.HelloAck(1), decode("""{"v":1,"type":"hello_ack","protocolVersion":1}"""))
        assertEquals(BeaconPacket.Close(sid, "信标已被破坏"), decode("""{"v":1,"type":"close","sessionId":"$sid","reason":"信标已被破坏"}"""))
        assertEquals(BeaconPacket.Close(sid, null), decode("""{"v":1,"type":"close","sessionId":"$sid","reason":null}"""))
        assertEquals(BeaconPacket.Close(sid, null), decode("""{"v":1,"type":"close","sessionId":"$sid"}"""))
        assertNull(decode("""{"v":1,"type":"hello_ack","protocolVersion":0}"""))
        assertNull(decode("""{"v":1,"type":"hello_ack"}"""))
        assertNull(decode("""{"v":1,"type":"close","sessionId":"nope"}"""))
        assertNull(decode("""{"v":1,"type":"close","sessionId":"$sid","reason":1}"""))
    }

    @Test fun `reject malformed envelope and schema violations`() {
        val bad = listOf(
            "\uFEFF$snapshot", "$snapshot {}", snapshot.dropLast(1), "", "[]", "null",
            snapshot.replace("\"v\":1", "\"v\":2"), snapshot.replace("\"v\":1", "\"v\":1.0"), snapshot.replace("\"v\":1", "\"v\":\"1\""),
            snapshot.replace("\"type\":\"snapshot\"", "\"type\":\"snapshots\""),
            snapshot.replace("\"v\":1", "\"v\":1,\"v\":1"), // duplicate key
            snapshot.replace("\"tier\":4", "\"tier\":4,\"tier\":4"),
            snapshot.replace("\"v\":1", "\"extra\":0,\"v\":1"), // unknown key
            snapshot.replace("\"open\":true,", ""), // missing required key
            snapshot.replace("\"open\":true", "\"open\":1"),
            snapshot.replace(sid, "not-a-uuid"),
            snapshot.replace("\"beaconChunkX\":5", "\"beaconChunkX\":6"), // chunk/block mismatch
            snapshot.replace("\"tier\":4", "\"tier\":5"),
            snapshot.replace("\"maxDistanceChunks\":12", "\"maxDistanceChunks\":13"),
            snapshot.replace("\"maxSelectedChunks\":256", "\"maxSelectedChunks\":-1"),
            snapshot.replace("\"defaultRadiusChunks\":3", "\"defaultRadiusChunks\":13"),
            snapshot.replace("\"peace\"", "\"thunder\""),
            snapshot.replace("[$core]", "[$core,$core]"), // duplicate core
            snapshot.replace("\"installed\":true", "\"installed\":true,\"slot\":0"),
            snapshot.replace("\"inventoryCount\":1", "\"inventoryCount\":-1"),
            snapshot.replace("[[0,0],[1,0]]", "[[0,0],[0,0]]"), // duplicate offset
            snapshot.replace("[[0,0],[1,0]]", "[[13,0]]"), // outside the grid
            snapshot.replace("\"maxDistanceChunks\":12", "\"maxDistanceChunks\":2").replace("[[0,0],[1,0]]", "[[3,0]]"),
            snapshot.replace("[[0,0],[1,0]]", "[[0,0,0]]"),
            snapshot.replace("[[0,0],[1,0]]", "[[0,\"0\"]]"),
            snapshot.replace("[[0,0],[1,0]]", "[[[0],0]]"), // pair element is not a number
            snapshot.replace("[[0,0],[1,0]]", "[[[[[0]]],0]]"), // nesting deeper than 4
            snapshot.replace("[[0,0],[1,0]]", "[[0,0" + "]".repeat(1)), // broken nesting
            snapshot.replace("\"beaconX\":81", "\"beaconX\":2147483648"),
            snapshot.replace("\"worldName\":\"world\"", "\"worldName\":\"\""),
            snapshot.replace("\"type\"", "'type'"),
            "[".repeat(3000) + "]".repeat(3000),
        )
        for (text in bad) assertNull(decode(text), text.take(160))
        assertNull(BeaconUiCodec.decode(snapshot.encodeToByteArray() + 0xc0.toByte()))
        assertNull(BeaconUiCodec.decode(ByteArray(0)))
        val padded = snapshot.encodeToByteArray() + ByteArray(BeaconUiCodec.MAX_IN - snapshot.encodeToByteArray().size) { 32 }
        assertNotNull(BeaconUiCodec.decode(padded))
        assertNull(BeaconUiCodec.decode(padded + 32.toByte()))
    }

    @Test fun `requests match the v1 contract byte for byte`() {
        assertEquals("""{"v":1,"type":"hello","modVersion":"0.1.0"}""", BeaconUiCodec.hello("0.1.0")!!.decodeToString())
        assertEquals("""{"v":1,"type":"install_core","sessionId":"$sid","coreType":"lightning"}""", BeaconUiCodec.installCore(sid, CoreType.LIGHTNING)!!.decodeToString())
        assertEquals("""{"v":1,"type":"remove_core","sessionId":"$sid","coreType":"rain"}""", BeaconUiCodec.removeCore(sid, CoreType.RAIN)!!.decodeToString())
        assertEquals("""{"v":1,"type":"uninstall_all","sessionId":"$sid"}""", BeaconUiCodec.uninstallAll(sid)!!.decodeToString())
        assertEquals("""{"v":1,"type":"fallback_vanilla","sessionId":"$sid"}""", BeaconUiCodec.fallbackVanilla(sid)!!.decodeToString())
        assertEquals("""{"v":1,"type":"close","sessionId":"$sid"}""", BeaconUiCodec.close(sid)!!.decodeToString())
        assertEquals("""{"v":1,"type":"save_chunks","sessionId":"$sid","offsets":[[-1,2],[0,0],[1,0]]}""",
            BeaconUiCodec.saveChunks(sid, setOf(ChunkOffset(1, 0), ChunkOffset(0, 0), ChunkOffset(-1, 2)))!!.decodeToString())
        assertEquals("""{"v":1,"type":"save_chunks","sessionId":"$sid","offsets":[]}""", BeaconUiCodec.saveChunks(sid, emptySet())!!.decodeToString())
        assertEquals(listOf("peace", "fire", "lightning", "snow", "rain"), CoreType.entries.map { it.id })
    }

    @Test fun `requests reject invalid input and stay within the C2S limit`() {
        assertNull(BeaconUiCodec.close("bad")); assertNull(BeaconUiCodec.installCore("", CoreType.FIRE))
        assertNull(BeaconUiCodec.saveChunks(sid, setOf(ChunkOffset(13, 0))))
        assertNull(BeaconUiCodec.saveChunks(sid, listOf(ChunkOffset(0, 0), ChunkOffset(0, 0))))
        listOf("", "  ", "a\n", "v".repeat(65), "\uD800").forEach { assertNull(BeaconUiCodec.hello(it), it) }
        val all = BeaconSelectionDraft.rect(ChunkOffset(-12, -12), ChunkOffset(12, 12))
        val bytes = BeaconUiCodec.saveChunks(sid, all)!!
        assertTrue(bytes.size <= BeaconUiCodec.MAX_OUT, "${bytes.size}")
    }

    @Test fun `round trip of every grid offset through a server style snapshot`() {
        val all = BeaconSelectionDraft.rect(ChunkOffset(-12, -12), ChunkOffset(12, 12)).toSet()
        val wire = BeaconUiCodec.saveChunks(sid, all)!!.decodeToString().substringAfter("\"offsets\":").dropLast(1)
        val s = decode(snapshot.replace("[[0,0],[1,0]]", wire).replace("\"maxSelectedChunks\":256", "\"maxSelectedChunks\":625")) as BeaconPacket.Snapshot
        assertEquals(all, s.selectedOffsets)
    }
}
