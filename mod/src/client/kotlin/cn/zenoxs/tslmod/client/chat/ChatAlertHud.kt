package cn.zenoxs.tslmod.client.chat

import cn.zenoxs.tslmod.client.TslModClient
import cn.zenoxs.tslmod.chat.ChatAlertSummary
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements
import cn.zenoxs.tslmod.client.mixin.chat.ChatComponentTabAccessor
import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier

internal object ChatAlertHud {
    fun install() {
        HudElementRegistry.attachElementAfter(VanillaHudElements.CHAT, Identifier.parse("tslmod:chat_alert")) { g, _ ->
            val cfg = TslModClient.config.chat
            val state = ChatTabs.state
            if (!cfg.tabsEnabled || !cfg.showClosedHudAlert || !state.ready) return@attachElementAfter
            val mc = Minecraft.getInstance()
            //? if >=26.2 {
            if (mc.gui.screen() != null || mc.gui.overlay() != null || mc.gui.hud.isHidden) return@attachElementAfter
            //?} else {
            /*if (mc.screen != null || mc.overlay != null || mc.options.hideGui) return@attachElementAfter
            *///?}
            val pm = state.unread("pm"); val mentions = state.totalMentions
            if (pm == 0 && mentions == 0) return@attachElementAfter
            val labels = ChatAlertSummary.labels(pm, mentions)
            // 与左下角实际绘制的是同一个组件（跟随频道时是分栏），按仍可见（含淡出中）的行避让。
            val chat = ChatTabView.routeHud(ChatTabView.vanillaChat())
            val access = chat as ChatComponentTabAccessor
            val now = ChatTabView.guiTicks()
            val ages = access.`tslmod$trimmedMessages`().asSequence().take(chat.linesPerPage).map { now - it.addedTime() }.toList()
            val rows = ChatAlertSummary.visibleRows(ages, chat.linesPerPage)
            val height = mc.font.lineHeight + 4
            val y = ChatAlertSummary.top(g.guiHeight(), rows, access.`tslmod$lineHeight`(), mc.options.chatScale().get(), height)
            val x = 2
            val right = x + 8 + labels.sumOf { mc.font.width(it) } + 6 * (labels.size - 1)
            val bg = 0xCF181C22.toInt()
            g.fill(x + 1, y, right - 1, y + height, bg)
            g.fill(x, y + 1, x + 1, y + height - 1, bg)
            g.fill(right - 1, y + 1, right, y + height - 1, bg)
            var tx = x + 4
            for (label in labels) {
                val color = if (label.startsWith('@')) 0xFFFFCC55.toInt() else 0xFFFFACDE.toInt()
                //? if >=26.1 {
                g.text(mc.font, label, tx, y + 2, color, false)
                //?} else {
                /*g.drawString(mc.font, label, tx, y + 2, color, false)
                *///?}
                tx += mc.font.width(label) + 6
            }
        }
    }
}
