package cn.zenoxs.tslmod.client.community

import cn.zenoxs.tslmod.community.UiText
import java.net.URI
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.resources.language.I18n
import net.minecraft.resources.Identifier
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor as Gfx
//?} else {
/*import net.minecraft.client.gui.GuiGraphics as Gfx
*///?}
//? if >=26.3 {
import com.mojang.blaze3d.Blaze3D
//?} else {
/*import net.minecraft.util.Util
*///?}

/**
 * 社区界面用到的全部 2D 绘制调用，版本差异集中在这里：
 * - 1.21.11：`GuiGraphics.drawString`；26.x：`GuiGraphicsExtractor.text`；
 * - `fill` / `enableScissor` / `blit(Identifier, x0, y0, x1, y1, u0, u1, v0, v1)` / `pose()` 四版同名同签名。
 */
internal class CommunityGfx(private val g: Gfx, val font: Font) {
    fun fill(x1: Int, y1: Int, x2: Int, y2: Int, argb: Int) {
        if (x2 > x1 && y2 > y1) g.fill(x1, y1, x2, y2, argb)
    }

    /** 1px 描边（不含填充）。 */
    fun border(x1: Int, y1: Int, x2: Int, y2: Int, argb: Int) {
        if (x2 - x1 < 2 || y2 - y1 < 2) { fill(x1, y1, x2, y2, argb); return }
        fill(x1, y1, x2, y1 + 1, argb)
        fill(x1, y2 - 1, x2, y2, argb)
        fill(x1, y1 + 1, x1 + 1, y2 - 1, argb)
        fill(x2 - 1, y1 + 1, x2, y2 - 1, argb)
    }

    fun text(s: String, x: Int, y: Int, argb: Int, shadow: Boolean = false) {
        //? if >=26.1 {
        g.text(font, s, x, y, argb, shadow)
        //?} else {
        /*g.drawString(font, s, x, y, argb, shadow)
        *///?}
    }

    fun width(s: String) = font.width(s)

    /** 贴整张纹理的一部分（UV 取值 0..1）到 (x, y, w, h)。 */
    fun blit(id: Identifier, x: Int, y: Int, w: Int, h: Int, u0: Float = 0f, u1: Float = 1f, v0: Float = 0f, v1: Float = 1f) {
        if (w > 0 && h > 0) g.blit(id, x, y, x + w, y + h, u0, u1, v0, v1)
    }

    fun scissor(x1: Int, y1: Int, x2: Int, y2: Int) = g.enableScissor(x1, y1, x2, y2)
    fun endScissor() = g.disableScissor()

    /** 以 ([x], [y]) 为原点放大 [scale] 倍后绘制（大号验证码）。 */
    fun scaled(x: Float, y: Float, scale: Float, draw: () -> Unit) {
        val pose = g.pose()
        pose.pushMatrix()
        pose.translate(x, y)
        pose.scale(scale, scale)
        try { draw() } finally { pose.popMatrix() }
    }
}

/** Minecraft 实例上的版本差异：当前界面、切换界面、打开浏览器、剪贴板，以及 [UiText] 的本地化。 */
internal object CommunityMc {
    val mc: Minecraft get() = Minecraft.getInstance()

    fun screen(): Screen? {
        //? if >=26.2 {
        return mc.gui.screen()
        //?} else {
        /*return mc.screen
        *///?}
    }

    fun setScreen(screen: Screen?) {
        //? if >=26.2 {
        mc.gui.setScreen(screen)
        //?} else {
        /*mc.setScreen(screen)
        *///?}
    }

    /** 只打开 http(s) 地址。 */
    fun openUri(url: String): Boolean {
        val uri = try { URI(url) } catch (_: Exception) { return false }
        if (uri.scheme != "https" && uri.scheme != "http") return false
        //? if >=26.3 {
        Blaze3D.openUri(uri)
        //?} else {
        /*Util.getPlatform().openUri(uri)
        *///?}
        return true
    }

    fun copy(text: String) = mc.keyboardHandler.setClipboard(text)

    fun resolve(text: UiText): String = when (text) {
        is UiText.Raw -> text.text
        is UiText.Key -> I18n.get(text.key, *text.args.toTypedArray())
    }

    fun tr(key: String, vararg args: Any): String = I18n.get(key, *args)
}
