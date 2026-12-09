package cn.zenoxs.tslmod.chat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChatHudPolicyTest {
    @Test fun `closed HUD follows only a concrete tab with tabs and following enabled`() {
        for (view in listOf("global", "local", "town", "pm", "pm:Alex")) assertTrue(ChatHudPolicy.follows(true, true, true, view))
        assertFalse(ChatHudPolicy.follows(true, true, true, "all"))
        assertFalse(ChatHudPolicy.follows(true, false, true, "global")) // 关闭跟随：合上看原版
        assertFalse(ChatHudPolicy.follows(false, true, true, "global"))
        assertFalse(ChatHudPolicy.follows(true, true, false, "global"))
    }

    @Test fun `HUD reading requires a visible HUD without any screen or overlay`() {
        assertTrue(ChatHudPolicy.hudReading(follows = true, screenOpen = false, overlayOpen = false, hudHidden = false))
        assertFalse(ChatHudPolicy.hudReading(follows = true, screenOpen = true, overlayOpen = false, hudHidden = false)) // 背包 / 暂停
        assertFalse(ChatHudPolicy.hudReading(follows = true, screenOpen = false, overlayOpen = true, hudHidden = false))
        assertFalse(ChatHudPolicy.hudReading(follows = true, screenOpen = false, overlayOpen = false, hudHidden = true)) // F1
        assertFalse(ChatHudPolicy.hudReading(follows = false, screenOpen = false, overlayOpen = false, hudHidden = false))
    }

    @Test fun `browsing covers the open chat screen and the followed HUD`() {
        assertTrue(ChatHudPolicy.browsing(tabsEnabled = true, chatOpen = true, hudReading = false))
        assertTrue(ChatHudPolicy.browsing(tabsEnabled = true, chatOpen = false, hudReading = true))
        assertFalse(ChatHudPolicy.browsing(tabsEnabled = true, chatOpen = false, hudReading = false))
        assertFalse(ChatHudPolicy.browsing(tabsEnabled = false, chatOpen = true, hudReading = false))
    }

    @Test fun `channel and private badges have independent switches`() {
        val cases = listOf(
            Triple("global", true to false, true), Triple("global", false to true, false),
            Triple("pm", true to false, false), Triple("pm", false to true, true),
        )
        for ((id, flags, expected) in cases) assertEquals(expected, ChatHudPolicy.showBadge(id, false, flags.first, flags.second), "$id $flags")
        assertFalse(ChatHudPolicy.showBadge("global", muted = true, showUnreadBadge = true, showPmUnreadBadge = true))
    }
}
