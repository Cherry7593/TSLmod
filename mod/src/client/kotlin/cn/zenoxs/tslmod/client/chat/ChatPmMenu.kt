package cn.zenoxs.tslmod.client.chat

import cn.zenoxs.tslmod.chat.PmPopup
import cn.zenoxs.tslmod.client.mixin.chat.ChatScreenAccessor
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component

/** Per-screen focus and event adapter. The original EditBox (and its draft/history) stays intact. */
internal class ChatPmMenu(private val screen: ChatScreen, font: Font) {
    private val popup = PmPopup()
    private val input get() = (screen as ChatScreenAccessor).`tslmod$input`()
    private val search = EditBox(font, 120, 12, Component.literal("搜索在线玩家")).apply {
        setBordered(false)
        setMaxLength(16)
        setHint(Component.literal("输入名字搜索…"))
        setResponder { popup.query = it }
    }
    val open get() = popup.mode != PmPopup.Mode.CLOSED

    fun close() { popup.close(); syncFocus() }

    private fun syncFocus() {
        if (popup.mode == PmPopup.Mode.PICKER) {
            if (screen.focused !== search) {
                search.value = popup.query
                input.setCanLoseFocus(true)
                screen.focused = search
            }
        } else if (screen.focused === search) {
            screen.focused = input
            input.setCanLoseFocus(false)
        }
    }

    private fun apply(action: PmPopup.Action) {
        when (action) {
            is PmPopup.Action.Select -> ChatTabs.select(action.id)
            is PmPopup.Action.Remove -> ChatTabs.closeContact(action.name)
            PmPopup.Action.Refresh -> ChatTabs.refreshOnline()
            PmPopup.Action.None -> Unit
        }
        syncFocus()
    }

    fun tabClick(arrow: Boolean) {
        val wasOpen = open
        if (arrow) { popup.toggle(); syncFocus() }
        else apply(popup.mainClick(ChatTabs.state.selected, ChatTabs.state.contacts))
        if (open && !wasOpen) ChatTabs.refreshOnline()
    }

    fun frame(x: Int, top: Int) = popup.layout(screen.width, x, top, ChatTabs.state.contacts,
        ChatTabs.state.onlinePlayers, Minecraft.getInstance().user.name)

    fun draw(c: ChatTabCanvas, f: PmPopup.Frame, mx: Int, my: Int) {
        PmPopupPainter.draw(c, f, ChatTabs.state, mx, my)
        if (f.mode == PmPopup.Mode.PICKER) {
            positionSearch(f)
            c.searchBox(search, mx, my)
        }
    }

    private fun positionSearch(f: PmPopup.Frame) {
        search.x = f.x + 5; search.y = f.top + 4; search.width = (f.width - 10).coerceAtLeast(1)
    }

    fun scroll(f: PmPopup.Frame, x: Double, y: Double, dy: Double) = popup.scroll(f, x, y, dy)

    fun click(f: PmPopup.Frame, event: MouseButtonEvent): Boolean {
        // Normalize GLFW/SDL buttons before crossing into the version-independent popup model.
        val button = when (event.button()) {
            InputConstants.MOUSE_BUTTON_LEFT -> 0
            InputConstants.MOUSE_BUTTON_MIDDLE -> 2
            else -> -1
        }
        val action = popup.click(f, event.x(), event.y(), button) ?: return false
        if (f.mode == PmPopup.Mode.PICKER && event.y() < f.bodyY && button == 0) {
            positionSearch(f); search.mouseClicked(event, false)
        }
        apply(action)
        return true
    }

    fun key(f: PmPopup.Frame, event: KeyEvent): Boolean {
        if (event.isEscape) { close(); return true }
        if (f.mode != PmPopup.Mode.PICKER) return false
        if (event.isConfirmation) {
            f.names.firstOrNull()?.let { close(); ChatTabs.select("pm:$it") }
        } else search.keyPressed(event)
        // Char/IME events route natively to screen.focused. Don't send the chat draft on Enter,
        // navigate its history, or let vanilla completion handle keys intended for this field.
        return true
    }
}
