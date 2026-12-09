package cn.zenoxs.tslmod.client.chat

import cn.zenoxs.tslmod.ChatConfig
import cn.zenoxs.tslmod.chat.ChatTabLayout
import cn.zenoxs.tslmod.chat.ChatTabLayout.SETTINGS_ROW as ROW
import cn.zenoxs.tslmod.client.TslModClient
import cn.zenoxs.tslmod.client.mixin.chat.ChatScreenAccessor
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import com.mojang.blaze3d.platform.InputConstants

/** 设置始终附着在同一个聊天界面上，不重建输入框，不改草稿、光标或历史。 */
internal class ChatSettingsMenu(private val screen: ChatScreen) {
    private data class Switch(val label: String, val enabled: (ChatConfig) -> Boolean, val toggle: (ChatConfig) -> ChatConfig)
    private companion object {
        const val TITLE = "TSL 聊天设置"
        const val TABS = 0
        val switches = listOf(
            Switch("频道页签", { it.tabsEnabled }, { it.copy(tabsEnabled = !it.tabsEnabled) }),
            Switch("左下栏跟随当前频道", { it.hudFollowsTab }, { it.copy(hudFollowsTab = !it.hudFollowsTab) }),
            Switch("频道未读红点", { it.showUnreadBadge }, { it.copy(showUnreadBadge = !it.showUnreadBadge) }),
            Switch("私聊未读红点", { it.showPmUnreadBadge }, { it.copy(showPmUnreadBadge = !it.showPmUnreadBadge) }),
            Switch("关闭聊天时提醒", { it.showClosedHudAlert }, { it.copy(showClosedHudAlert = !it.showClosedHudAlert) }),
            Switch("消息时间戳", { it.showTimestamps }, { it.copy(showTimestamps = !it.showTimestamps) }),
            Switch("Ctrl + 点击复制", { it.ctrlClickCopy }, { it.copy(ctrlClickCopy = !it.ctrlClickCopy) }),
        )
    }

    var open = false
        private set
    private var failed = false
    private var focus = 0
    private val input get() = (screen as ChatScreenAccessor).`tslmod$input`()
    private val rowTop get() = ChatTabLayout.rowTop(screen.height)
    private val right get() = screen.width - ChatTabLayout.EDGE
    private val font get() = Minecraft.getInstance().font
    private val panel get() = ChatTabLayout.SettingsPanel(screen.width, screen.height, switches.size,
        switches.maxOf { font.width(it.label) }, maxOf(font.width("开"), font.width("关")))

    fun gearHit(x: Double, y: Double) = x >= ChatTabLayout.gearX(screen.width) && x < right &&
        y >= rowTop && y < rowTop + ChatTabLayout.ROW_HEIGHT

    fun show() {
        if (open) return
        open = true; focus = 0; failed = false
        input.setCanLoseFocus(true)
        screen.focused = null
    }

    fun close() {
        if (!open) return
        open = false; failed = false
        screen.focused = input
        input.setCanLoseFocus(false)
    }

    private fun activate(index: Int) {
        val current = TslModClient.config
        val nextChat = switches[index].toggle(current.chat)
        val next = current.copy(chat = nextChat)
        failed = !TslModClient.updateConfig(next)
        if (!failed) {
            if (index == TABS && nextChat.tabsEnabled) ChatTabs.state.markSelectedRead()
            // 切换跟随 / 红点 / 时间戳等都立刻按新设置重建分栏，页签与左下角下一帧即生效。
            ChatTabView.presentationChanged()
            if (index == TABS) close()
        }
    }

    fun key(event: KeyEvent) {
        when {
            event.isEscape -> close()
            event.isUp || (event.key() == InputConstants.KEY_TAB && event.hasShiftDown()) -> focus = Math.floorMod(focus - 1, switches.size)
            event.isDown || event.key() == InputConstants.KEY_TAB -> focus = (focus + 1) % switches.size
            event.isConfirmation || event.key() == InputConstants.KEY_SPACE -> activate(focus)
        }
    }

    fun click(event: MouseButtonEvent) {
        val x = event.x(); val y = event.y(); val p = panel
        if (!p.contains(x, y)) { close(); return }
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) p.rowAt(x, y)?.let { focus = it; activate(it) }
    }

    fun drawGear(c: ChatTabCanvas, mx: Int, my: Int) {
        val x = ChatTabLayout.gearX(screen.width)
        val hovered = gearHit(mx.toDouble(), my.toDouble())
        c.fill(x, rowTop, right, rowTop + ChatTabLayout.ROW_HEIGHT, if (hovered || open) 0xD0000000.toInt() else 0x70000000)
        c.text("⚙", x + (right - x - c.font.width("⚙")) / 2, rowTop + 2, if (hovered || open) -1 else 0xFFBBBBBB.toInt())
        if (hovered && !open) {
            val bottom = panel.bottom
            val tx = right - c.font.width(TITLE) - 6
            c.fill(tx, bottom - ROW, right, bottom, 0xF0121216.toInt())
            c.text(TITLE, tx + 3, bottom - ROW + 3, -1)
        }
    }

    fun drawPanel(c: ChatTabCanvas, mx: Int, my: Int) {
        val p = panel; val left = p.left; val top = p.top
        c.fill(left, top, right, p.bottom, 0xF0121216.toInt())
        if (failed) c.text("保存失败，检查配置后重试", left + 5, top + 4, 0xFFFF9085.toInt())
        else c.text(TITLE, left + 5, top + 4, -1)
        val hover = p.rowAt(mx.toDouble(), my.toDouble())
        switches.forEachIndexed { i, item ->
            val y = p.switchY(i)
            if (i == (hover ?: focus)) c.fill(left + 1, y, right - 1, y + ROW, 0xFF38383B.toInt())
            c.text(item.label, left + 5, y + 3, -1)
            val on = item.enabled(TslModClient.config.chat)
            val status = if (on) "开" else "关"
            c.text(status, right - c.font.width(status) - 5, y + 3, if (on) 0xFF97DEAD.toInt() else 0xFFBBBBBB.toInt())
        }
    }
}
