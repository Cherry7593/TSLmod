package cn.zenoxs.tslmod.beacon

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class BeaconSessionLayoutTest {
    private class Conn

    @Test fun `hello waits for channel registration and is sent once per advertisement`() {
        val s = BeaconSession<Conn>()
        val a = Conn()
        var canSend = false
        var hellos = 0
        val hello = { if (canSend) { hellos++; true } else false }
        s.join(a, hello) // JOIN 先于 REGISTER：服务端尚未宣告，不盲发
        assertEquals(0, hellos); assertFalse(s.receivingFrom(a))
        canSend = true
        s.register(a, hello); s.register(a, hello)
        assertEquals(1, hellos); assertTrue(s.receivingFrom(a))
        assertTrue(s.unregister(a)); assertFalse(s.receivingFrom(a))
        s.register(a, hello) // 重新宣告后再打一次招呼
        assertEquals(2, hellos); assertTrue(s.receivingFrom(a))
        s.acknowledge(1); assertEquals(1, s.protocolVersion)
    }

    @Test fun `stale connections are ignored`() {
        val s = BeaconSession<Conn>()
        val old = Conn(); val next = Conn()
        s.join(old) { true }
        s.join(next) { true }
        assertFalse(s.receivingFrom(old)); assertTrue(s.receivingFrom(next)); assertFalse(s.receivingFrom(null))
        s.register(old) { fail("old connection must not greet") }
        assertFalse(s.unregister(old)); assertFalse(s.disconnect(old))
        assertTrue(s.disconnect(next)); assertFalse(s.receivingFrom(next))
    }

    @Test fun `viewport maps cells both ways and keeps the anchor while zooming`() {
        val v = BeaconViewport()
        val (left, top, w, h) = listOf(10, 20, 250, 250)
        assertEquals(10f, v.cellSize(w, h))
        assertEquals(ChunkOffset(0, 0), v.cellAt(135.0, 145.0, left, top, w, h))
        assertEquals(ChunkOffset(-12, -12), v.cellAt(10.0, 20.0, left, top, w, h))
        assertEquals(ChunkOffset(12, 12), v.cellAt(259.0, 269.0, left, top, w, h))
        assertNull(v.cellAt(260.0, 145.0, left, top, w, h))
        assertEquals(130f, v.cellLeft(0, left, w, h)); assertEquals(140f, v.cellLeft(1, left, w, h))
        v.zoomAt(2f, 200.0, 145.0, left, top, w, h)
        assertEquals(ChunkOffset(7, 0), v.cellAt(200.0, 145.0, left, top, w, h))
        assertEquals(6.5, v.offsetX(200.0, left, w, h), 1e-4)
        v.panByPixels(-10_000.0, 0.0, w, h)
        assertEquals(6.25f, v.panX, 1e-4f) // 夹在网格边缘，不露出空白
        v.fit(1, w, h)
        assertEquals(0f, v.panX); assertEquals(BeaconViewport.MAX_ZOOM, v.zoom)
        v.fit(3, w, h); assertEquals(25f / 9f, v.zoom, 1e-4f)
        v.fit(12, w, h); assertEquals(BeaconViewport.MIN_ZOOM, v.zoom)
    }

    @Test fun `text wrap and button flow`() {
        val width = { s: String -> s.length * 9 }
        assertEquals(listOf("阻止选定区块", "内自然生成敌", "对生物"), BeaconText.wrap("阻止选定区块内自然生成敌对生物", 54, width))
        assertEquals(listOf(""), BeaconText.wrap("", 10, width))
        assertEquals(listOf("ab", "cd"), BeaconText.wrap("ab cd", 18, width))
        val placed = BeaconText.flow(listOf(30, 30, 30, 30), 99, 2, 8, setOf(2))
        assertEquals(listOf(0 to 0, 0 to 32, 1 to 0, 1 to 32), placed)
        assertEquals(listOf(0 to 0, 0 to 32, 0 to 70), BeaconText.flow(listOf(30, 30, 30), 120, 2, 8, setOf(2)))
    }
}
