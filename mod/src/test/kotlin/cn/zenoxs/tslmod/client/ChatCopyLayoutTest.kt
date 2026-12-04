package cn.zenoxs.tslmod.client

import java.time.ZoneId
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ChatCopyLayoutTest {
    @Test fun `scaled rows include their top edge but not the queue below or rows offscreen`() {
        // floor((201 - 40) / .75) = 214; GUI bottom = 160.5, line height = 12 GUI pixels.
        fun row(y: Double) = ChatCopyLayout.lineIndex(y, 201, .75f, 16, 2, 3, 10)
        assertEquals(3, row(160.49))
        assertEquals(3, row(148.5))
        assertEquals(4, row(148.49))
        assertNull(row(160.5))
        assertNull(row(136.49))
        assertNull(ChatCopyLayout.lineIndex(148.49, 201, .75f, 16, 2, 3, 4))
    }

    @Test fun `legacy wrapped rows count bottom markers including a partially trimmed oldest message`() {
        val ends = listOf(true, false, true, true, false, false)
        assertEquals(listOf(0, 0, 1, 2, 2, 2), ends.indices.map { ChatCopyLayout.messageIndex(it, ends::get) })
    }

    @Test fun `clipboard keeps original timestamps links and line breaks but not legacy formatting`() {
        val body = "[09:30] §aAlice§R\nhttps://example.test §?"
        assertEquals("[09:30] Alice\nhttps://example.test §?", ChatCopyLayout.clipboardText(body))
    }

    @Test fun `timestamp uses wire milliseconds in local zone with leading zeros`() {
        assertEquals("[08:01] ", ChatCopyLayout.timestamp(60_000, ZoneId.of("Asia/Shanghai")))
    }
}
