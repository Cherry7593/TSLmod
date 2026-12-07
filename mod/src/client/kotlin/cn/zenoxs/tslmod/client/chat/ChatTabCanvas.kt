package cn.zenoxs.tslmod.client.chat

import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor as Gfx
//?} else {
/*import net.minecraft.client.gui.GuiGraphics as Gfx
*///?}

/**
 * 页签 UI 用到的全部绘制调用。版本差异只在这里：
 * - 1.21.11：`GuiGraphics` + `drawString`，Fabric 事件 `ScreenEvents.afterRender`；
 * - 26.x：`GuiGraphicsExtractor` + `text`，Fabric 事件 `ScreenEvents.afterExtract`。
 * `fill(IIIII)` 四版同名同签名。颜色一律 ARGB（alpha 为 0 的文字不显示）。
 */
internal class ChatTabCanvas private constructor(private val g: Gfx, val font: Font) {
    fun fill(x1: Int, y1: Int, x2: Int, y2: Int, argb: Int) {
        if (x2 > x1 && y2 > y1) g.fill(x1, y1, x2, y2, argb)
    }

    fun text(s: String, x: Int, y: Int, argb: Int) {
        //? if >=26.1 {
        g.text(font, s, x, y, argb, false)
        //?} else {
        /*g.drawString(font, s, x, y, argb, false)
        *///?}
    }

    fun searchBox(box: EditBox, mouseX: Int, mouseY: Int) {
        //? if >=26.1 {
        box.extractRenderState(g, mouseX, mouseY, 0f)
        //?} else {
        /*box.render(g, mouseX, mouseY, 0f)
        *///?}
    }

    companion object {
        /**
         * 在 [screen] 整体绘制完成后（含原版命令补全、延迟 tooltip）回调 [draw]，坐标为 GUI 像素。
         * 只能在该界面的 `ScreenEvents.AFTER_INIT` 里调用；Fabric 会在界面重新 init 时清空这些监听。
         */
        fun afterRender(screen: Screen, font: Font, draw: (ChatTabCanvas, Int, Int) -> Unit) {
            //? if >=26.1 {
            ScreenEvents.afterExtract(screen).register { _, g, mouseX, mouseY, _ -> draw(ChatTabCanvas(g, font), mouseX, mouseY) }
            //?} else {
            /*ScreenEvents.afterRender(screen).register { _, g, mouseX, mouseY, _ -> draw(ChatTabCanvas(g, font), mouseX, mouseY) }
            *///?}
        }
    }
}
