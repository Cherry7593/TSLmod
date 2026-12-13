package cn.zenoxs.tslmod.client.beacon

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor as Gfx
//?} else {
/*import net.minecraft.client.gui.GuiGraphics as Gfx
*///?}

/**
 * 信标工作台用到的全部 2D 绘制调用，版本差异集中在这里：
 * - 1.21.11：`GuiGraphics.drawString`；26.x：`GuiGraphicsExtractor.text`；
 * - `fill` / `enableScissor` / `pose()`（JOML `Matrix3x2fStack`）四版同名同签名。
 */
internal class BeaconGfx(private val g: Gfx, val font: Font) {
    fun fill(x1: Int, y1: Int, x2: Int, y2: Int, argb: Int) {
        if (x2 > x1 && y2 > y1) g.fill(x1, y1, x2, y2, argb)
    }

    fun blit(id: Identifier, x0: Int, y0: Int, x1: Int, y1: Int) {
        g.blit(id, x0, y0, x1, y1, 0f, 1f, 0f, 1f)
    }

    /** 1px 描边（不含填充）。 */
    fun border(x1: Int, y1: Int, x2: Int, y2: Int, argb: Int) {
        if (x2 - x1 < 2 || y2 - y1 < 2) { fill(x1, y1, x2, y2, argb); return }
        fill(x1, y1, x2, y1 + 1, argb)
        fill(x1, y2 - 1, x2, y2, argb)
        fill(x1, y1 + 1, x1 + 1, y2 - 1, argb)
        fill(x2 - 1, y1 + 1, x2, y2 - 1, argb)
    }

    /** 1px 虚线框：[dash] 实 + [dash] 空。 */
    fun dashed(x1: Int, y1: Int, x2: Int, y2: Int, argb: Int, dash: Int = 2) {
        val step = dash * 2
        var x = x1
        while (x < x2) { fill(x, y1, minOf(x + dash, x2), y1 + 1, argb); fill(x, y2 - 1, minOf(x + dash, x2), y2, argb); x += step }
        var y = y1
        while (y < y2) { fill(x1, y, x1 + 1, minOf(y + dash, y2), argb); fill(x2 - 1, y, x2, minOf(y + dash, y2), argb); y += step }
    }

    fun text(s: String, x: Int, y: Int, argb: Int, shadow: Boolean = false) {
        //? if >=26.1 {
        g.text(font, s, x, y, argb, shadow)
        //?} else {
        /*g.drawString(font, s, x, y, argb, shadow)
        *///?}
    }

    fun width(s: String) = font.width(s)

    fun scissor(x1: Int, y1: Int, x2: Int, y2: Int) = g.enableScissor(x1, y1, x2, y2)
    fun endScissor() = g.disableScissor()

    /** 以 ([x], [y]) 为中心旋转 [radians]（屏幕坐标系下顺时针为正）后绘制。 */
    fun rotated(x: Float, y: Float, radians: Float, draw: () -> Unit) {
        val pose = g.pose()
        pose.pushMatrix()
        pose.translate(x, y)
        pose.rotate(radians)
        try { draw() } finally { pose.popMatrix() }
    }
}

/** Minecraft 实例上的版本差异：当前界面、切换界面、动作栏提示。 */
internal object BeaconMc {
    fun screen(mc: Minecraft): Screen? {
        //? if >=26.2 {
        return mc.gui.screen()
        //?} else {
        /*return mc.screen
        *///?}
    }

    fun setScreen(mc: Minecraft, screen: Screen?) {
        //? if >=26.2 {
        mc.gui.setScreen(screen)
        //?} else {
        /*mc.setScreen(screen)
        *///?}
    }

    /** 轻量提示（动作栏 / overlay message）。 */
    fun overlay(mc: Minecraft, text: String) {
        val player = mc.player ?: return
        //? if >=26.1 {
        player.sendOverlayMessage(Component.literal(text))
        //?} else {
        /*player.displayClientMessage(Component.literal(text), true)
        *///?}
    }
}
