package cn.zenoxs.tslmod.client.community

import cn.zenoxs.tslmod.community.CommunityText
import cn.zenoxs.tslmod.community.ImageRef
import com.mojang.blaze3d.platform.InputConstants
import kotlin.math.max
import kotlin.math.min
import net.minecraft.client.input.KeyEvent

/** 大图查看：等比完整显示 `full` 图，左右切换（按钮或方向键），Esc 返回。 */
internal class CommunityImageViewer(parent: CommunityScreen, private val images: List<ImageRef>, start: Int) : CommunityScreen(parent) {
    private var index = start.coerceIn(0, max(0, images.size - 1))

    override fun panelBox() = Box(0, 0, width, height)

    override fun drawContent(g: CommunityGfx, mx: Int, my: Int) {
        g.fill(0, 0, width, height, 0xE8000000.toInt())
        if (images.isEmpty()) return
        val image = images[index]
        val area = Box(SIDE, 24, width - SIDE * 2, height - 24 - 10)
        when (val entry = CommunityTextures.remote(image.full)) {
            is CommunityTextures.Entry.Ready -> {
                val scale = min(area.w.toFloat() / entry.width, area.h.toFloat() / entry.height)
                val w = max(1, (entry.width * scale).toInt())
                val h = max(1, (entry.height * scale).toInt())
                g.blit(entry.id, area.x + (area.w - w) / 2, area.y + (area.h - h) / 2, w, h)
            }
            CommunityTextures.Entry.Loading -> centered(g, tr(CommunityText.LOADING), area.x, area.y, area.w, area.h, SOFT)
            CommunityTextures.Entry.Failed -> centered(g, tr(CommunityText.IMAGE_FAILED), area.x, area.y, area.w, area.h, WARN)
        }
        val counter = "${index + 1} / ${images.size}"
        g.text(counter, (width - g.width(counter)) / 2, 8, SOFT)
        val close = "×"
        val cx = width - 20
        val closeHover = mx >= cx && my >= 4 && mx < cx + 16 && my < 20
        if (closeHover) g.fill(cx, 4, cx + 16, 20, 0x60FF6B5E)
        g.text(close, cx + (16 - g.width(close)) / 2, 8, TEXT)
        clickable(cx, 4, 16, 16) { back() }
        if (images.size > 1) {
            arrow(g, "‹", 4, mx, my) { step(-1) }
            arrow(g, "›", width - 4 - ARROW_W, mx, my) { step(1) }
        }
    }

    private fun arrow(g: CommunityGfx, glyph: String, x: Int, mx: Int, my: Int, action: () -> Unit) {
        val y = height / 2 - 16
        val hovered = mx >= x && my >= y && mx < x + ARROW_W && my < y + 32
        g.fill(x, y, x + ARROW_W, y + 32, if (hovered) 0x60FFFFFF else 0x30FFFFFF)
        g.scaled(x + (ARROW_W - g.width(glyph) * 2) / 2f, y + 8f, 2f) { g.text(glyph, 0, 0, TEXT) }
        clickable(x, y, ARROW_W, 32, action)
    }

    private fun step(delta: Int) {
        if (images.size > 1) index = Math.floorMod(index + delta, images.size)
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        when (event.key()) {
            InputConstants.KEY_LEFT -> { step(-1); return true }
            InputConstants.KEY_RIGHT -> { step(1); return true }
        }
        return super.keyPressed(event)
    }

    companion object {
        private const val ARROW_W = 20
        private const val SIDE = 28
    }
}
