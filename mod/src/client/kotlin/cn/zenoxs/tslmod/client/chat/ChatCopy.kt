package cn.zenoxs.tslmod.client.chat

import cn.zenoxs.tslmod.client.TslModClient
import cn.zenoxs.tslmod.chat.ChatCopyLayout
import cn.zenoxs.tslmod.chat.ChatTabLayout
import cn.zenoxs.tslmod.client.mixin.chat.ChatComponentTabAccessor
import com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT
import java.lang.ref.WeakReference
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.input.MouseButtonEvent

internal object ChatCopy {
    private var noticeScreen = WeakReference<ChatScreen>(null)
    private var copiedAt = 0L

    fun click(screen: ChatScreen, event: MouseButtonEvent): Boolean {
        if (!TslModClient.config.chat.tabsEnabled || !TslModClient.config.chat.ctrlClickCopy || event.button() != MOUSE_BUTTON_LEFT ||
            !(event.hasControlDown() || event.hasControlDownWithQuirk())) return false
        val mc = Minecraft.getInstance()
        val chat = ChatTabView.route(ChatTabView.vanillaChat())
        val access = chat as ChatComponentTabAccessor
        //? if <26.1 {
        /*if (access.`tslmod$isChatHidden`()) return false
        *///?}
        val lines = access.`tslmod$trimmedMessages`()
        val scale = mc.options.chatScale().get().toFloat()
        val index = ChatCopyLayout.lineIndex(event.y(), screen.height, scale, access.`tslmod$lineHeight`(),
            chat.linesPerPage, access.`tslmod$scrollPos`(), lines.size) ?: return false
        val line = lines[index]
        val x = event.x() / scale - 4
        if (x < 0 || x >= mc.font.width(line.content())) return false

        // 26.x 的显示行直指父消息（已由原版过滤）；1.21.11 没有来源过滤器，也没有 parent。
        //? if >=26.1 {
        val message = line.parent()
        //?} else {
        /*val parent = ChatCopyLayout.messageIndex(index) { lines[it].endOfEntry() }
        val message = access.`tslmod$allMessages`().getOrNull(parent) ?: return false
        *///?}
        val body = ChatTabView.copyBody(chat, message) ?: return false
        mc.keyboardHandler.clipboard = ChatCopyLayout.clipboardText(body)
        noticeScreen = WeakReference(screen)
        copiedAt = System.nanoTime()
        return true
    }

    fun draw(canvas: ChatTabCanvas, screen: ChatScreen) {
        if (noticeScreen.get() !== screen || System.nanoTime() - copiedAt >= 1_500_000_000L) return
        val text = "已复制消息"
        val right = screen.width - 4
        val left = right - canvas.font.width(text) - 8
        val y = ChatTabLayout.rowTop(screen.height) - 16
        canvas.fill(left, y, right, y + 14, 0xD0000000.toInt())
        canvas.text(text, left + 4, y + 3, -1)
    }
}
