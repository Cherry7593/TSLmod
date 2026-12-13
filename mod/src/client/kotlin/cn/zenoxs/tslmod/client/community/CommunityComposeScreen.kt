package cn.zenoxs.tslmod.client.community

import cn.zenoxs.tslmod.community.ApiResult
import cn.zenoxs.tslmod.community.CommunityImages
import cn.zenoxs.tslmod.community.CommunityText
import cn.zenoxs.tslmod.community.ImageFormat
import cn.zenoxs.tslmod.community.PickedImage
import cn.zenoxs.tslmod.community.RequestIds
import cn.zenoxs.tslmod.community.SubmitKey
import cn.zenoxs.tslmod.community.UiText
import java.nio.file.Path
import kotlin.math.max
import kotlin.math.min
import net.minecraft.client.gui.components.MultiLineEditBox
import net.minecraft.network.chat.Component

/**
 * 发动态：多行正文（上限 2000 字）+ 最多 9 张图。图片来自系统选图框、拖进窗口或最近截图；
 * 本地只校验格式、数量与大小，原图原样上传。发布带 requestId，网络失败后再点「发布」复用同一个编号。
 */
internal class CommunityComposeScreen(private val feed: CommunityFeedScreen) : CommunityScreen(feed) {
    // 没发出去就关掉时保留草稿与它的 requestId（本次游戏内、同一个登录），下次打开接着写；
    // 响应丢失后重开再发，仍是同一个编号，不会重复发帖。发成功才清空。
    private val draft = Draft.current()
    private var content by draft::content
    private var images by draft::images
    private val submitKey get() = draft.submitKey
    // 发布期间锁住正文：上传的是按下「发布」那一刻的快照，之后再写的字不会在成功后被清掉
    private var publishing = false
        set(value) { field = value; if (::editor.isInitialized) editor.active = !value }
    private var shots: List<Path>? = null
    private lateinit var editor: MultiLineEditBox

    private class Layout(val panel: Box, val text: Box, val remainingY: Int, val thumbsY: Int, val cell: Int, val hint: List<String>, val hintY: Int, val buttonsY: Int)

    private val screenshotDir: Path get() = CommunityMc.mc.gameDirectory.toPath().resolve("screenshots")

    override fun panelBox() = panel(420, 330)

    private fun layout(): Layout {
        val p = panelBox()
        val w = p.w - 16
        val buttonsY = p.bottom - 8 - BUTTON_H
        val hint = wrap(tr(CommunityText.DROP_HINT), w)
        val hintY = buttonsY - 5 - hint.size * LINE
        val cell = min(44, (w - (CommunityImages.MAX_IMAGES - 1) * GAP) / CommunityImages.MAX_IMAGES)
        val thumbsY = hintY - 4 - cell
        val remainingY = thumbsY - 4 - LINE
        val top = p.y + 24
        return Layout(p, Box(p.x + 8, top, w, max(30, remainingY - 2 - top)), remainingY, thumbsY, cell, hint, hintY, buttonsY)
    }

    override fun init() {
        super.init()
        val l = layout()
        editor = MultiLineEditBox.builder()
            .setX(l.text.x).setY(l.text.y)
            .setPlaceholder(Component.translatable(CommunityText.COMPOSE_PLACEHOLDER))
            // 原版字数角标画在输入框正下方，会和「还能写 N 字」重叠：只保留我们自己的提示
            .setShowDecorations(false)
            .build(font, l.text.w, l.text.h, Component.translatable(CommunityText.COMPOSE_TITLE))
        editor.setCharacterLimit(CommunityImages.MAX_CONTENT_CHARS)
        editor.value = content
        editor.setValueListener { content = it }
        editor.active = !publishing
        addRenderableWidget(editor)
        setInitialFocus(editor)
    }

    // ---- 图片 ------------------------------------------------------------------------------------

    private fun addImages(paths: List<Path>) {
        if (publishing) return
        val (next, problem) = CommunityImages.addAll(images, paths, content)
        images = next
        problem?.let { toast(it, WARN) }
    }

    override fun onFilesDrop(paths: List<Path>) = addImages(paths)

    private fun openShots() {
        val list = CommunityImages.recentScreenshots(screenshotDir)
        if (list.isEmpty()) { toast(UiText.key(CommunityText.NO_SCREENSHOTS), WARN); return }
        shots = list
        modal = true
    }

    override fun onModalDismiss() {
        shots = null
        modal = false
    }

    // ---- 发布 ------------------------------------------------------------------------------------

    private fun publish() {
        if (publishing) return
        // 选好之后文件可能被改动：发布前重新核对一遍
        val checked = images.map { CommunityImages.inspect(it.path) }
        checked.firstOrNull { it is CommunityImages.Check.Rejected }?.let { toast((it as CommunityImages.Check.Rejected).reason, WARN); return }
        val current = checked.map { (it as CommunityImages.Check.Ok).image }
        CommunityImages.validateDraft(content, current)?.let { toast(it, WARN); return }
        images = current
        // 指纹含每张图的路径、大小与修改时间：同一路径换了内容也换新编号
        val requestId = submitKey.idFor(content to current)
        publishing = true
        call(CommunityClient.api.publish(content, current, requestId)) { result ->
            publishing = false
            when (result) {
                is ApiResult.Ok -> {
                    Draft.clear()
                    back()
                    feed.onPublished()
                }
                is ApiResult.Failure -> {
                    if (result.status in 400..499 && !result.rateLimited) submitKey.settle()
                    fail(result)
                }
                is ApiResult.NetworkError -> fail(result)
            }
        }
    }

    // ---- 绘制 ------------------------------------------------------------------------------------

    override fun drawContent(g: CommunityGfx, mx: Int, my: Int) {
        val l = layout()
        val p = l.panel
        drawPanel(g, p)
        drawTitle(g, p, tr(CommunityText.COMPOSE_TITLE))

        val remaining = tr(CommunityText.COMPOSE_REMAINING, max(0, CommunityImages.MAX_CONTENT_CHARS - content.length))
        g.text(remaining, l.text.right - g.width(remaining), l.remainingY, if (content.length >= CommunityImages.MAX_CONTENT_CHARS) WARN else DIM)

        var x = l.text.x
        images.toList().forEach { image ->
            drawThumb(g, image, x, l.thumbsY, l.cell, mx, my)
            x += l.cell + GAP
        }
        if (images.size < CommunityImages.MAX_IMAGES) {
            g.border(x, l.thumbsY, x + l.cell, l.thumbsY + l.cell, 0x30FFFFFF)
            val count = "${images.size}/${CommunityImages.MAX_IMAGES}"
            centered(g, count, x, l.thumbsY, l.cell, l.cell, MUTED)
        }
        l.hint.forEachIndexed { i, line -> g.text(line, l.text.x, l.hintY + i * LINE, MUTED) }

        val publishLabel = tr(if (publishing) CommunityText.PUBLISHING else CommunityText.PUBLISH)
        val cancel = tr(CommunityText.CANCEL)
        val pw = max(buttonWidth(tr(CommunityText.PUBLISH)), buttonWidth(tr(CommunityText.PUBLISHING)))
        val px = l.text.right - pw
        val cx = px - 4 - buttonWidth(cancel)
        button(g, px, l.buttonsY, publishLabel, mx, my, if (publishing) Style.DISABLED else Style.PRIMARY, pw) { publish() }
        button(g, cx, l.buttonsY, cancel, mx, my) { back() }
        // 左侧两个按钮在窄窗口下按剩余宽度收窄（文字省略），不与右侧按钮重叠
        val idle = if (publishing) Style.DISABLED else Style.NORMAL
        val addLabel = tr(CommunityText.ADD_IMAGE)
        val shotsLabel = tr(CommunityText.RECENT_SCREENSHOTS)
        val room = (cx - 8 - l.text.x - 4) / 2
        val bx = l.text.x + button(g, l.text.x, l.buttonsY, addLabel, mx, my, idle, min(buttonWidth(addLabel), room)) {
            CommunityFilePicker.pick(addLabel, screenshotDir) { addImages(it) }
        } + 4
        button(g, bx, l.buttonsY, shotsLabel, mx, my, idle, min(buttonWidth(shotsLabel), room)) { openShots() }
    }

    private fun drawThumb(g: CommunityGfx, image: PickedImage, x: Int, y: Int, cell: Int, mx: Int, my: Int) {
        g.fill(x, y, x + cell, y + cell, PLACEHOLDER)
        val entry = if (image.format == ImageFormat.PNG) CommunityTextures.local(image.path) else null
        if (entry is CommunityTextures.Entry.Ready) {
            cover(g, entry, x, y, cell, cell)
        } else {
            val name = ellipsize(image.path.fileName.toString(), cell - 4)
            g.text(name, x + (cell - g.width(name)) / 2, y + (cell - 8) / 2, DIM)
        }
        if (!publishing) {
            val cx = x + cell - 10
            val hovered = mx >= cx && my >= y && mx < x + cell && my < y + 10
            g.fill(cx, y, x + cell, y + 10, if (hovered) 0xE0FF6B5E.toInt() else 0xA0000000.toInt())
            g.text("×", cx + (10 - g.width("×") + 1) / 2, y + 1, TEXT)
            clickable(cx, y, 10, 10) { images = images.filterNot { it.path == image.path } }
        }
    }

    override fun drawOverlay(g: CommunityGfx, mx: Int, my: Int) {
        val list = shots ?: return
        val p = panelBox()
        g.fill(p.x, p.y, p.right, p.bottom, 0xB0000000.toInt())
        val cols = 4
        val rows = (list.size + cols - 1) / cols
        val boxW = p.w - 20
        val cellW = (boxW - 16 - (cols - 1) * GAP) / cols
        val cellH = min(cellW * 9 / 16, (p.h - 20 - 30 - (rows - 1) * GAP) / max(1, rows))
        val boxH = 26 + rows * cellH + (rows - 1) * GAP + 8
        val bx = p.x + 10
        val by = p.y + (p.h - boxH) / 2
        g.fill(bx, by, bx + boxW, by + boxH, TOAST_BG)
        g.border(bx, by, bx + boxW, by + boxH, PANEL_EDGE)
        g.text(tr(CommunityText.RECENT_SCREENSHOTS), bx + 8, by + 8, TEXT)
        clickable(bx, by, boxW, boxH) {} // 面板内空白处不关闭
        val cx = bx + boxW - 18
        g.text("×", cx + 5, by + 7, if (mx >= cx && my >= by + 4 && mx < cx + 14 && my < by + 18) WARN else SOFT)
        clickable(cx, by + 4, 14, 14) { onModalDismiss() }
        list.forEachIndexed { i, path ->
            val x = bx + 8 + (i % cols) * (cellW + GAP)
            val y = by + 22 + (i / cols) * (cellH + GAP)
            g.fill(x, y, x + cellW, y + cellH, PLACEHOLDER)
            when (val entry = CommunityTextures.local(path)) {
                is CommunityTextures.Entry.Ready -> cover(g, entry, x, y, cellW, cellH)
                CommunityTextures.Entry.Loading -> centered(g, tr(CommunityText.LOADING), x, y, cellW, cellH, MUTED)
                CommunityTextures.Entry.Failed -> centered(g, tr(CommunityText.IMAGE_FAILED), x, y, cellW, cellH, MUTED)
            }
            val picked = images.any { it.path == path.toAbsolutePath().normalize() }
            if (picked) g.border(x, y, x + cellW, y + cellH, ACCENT)
            else if (mx >= x && my >= y && mx < x + cellW && my < y + cellH) g.border(x, y, x + cellW, y + cellH, 0xA0FFFFFF.toInt())
            clickable(x, y, cellW, cellH) { addImages(listOf(path)) }
        }
    }

    /** 发动态草稿：绑定到当时的会话代次，退出、失效或重新登录（哪怕同一令牌）后作废。 */
    private class Draft(val owner: Long) {
        var content = ""
        var images: List<PickedImage> = emptyList()
        val submitKey = SubmitKey { RequestIds.generate("p") }

        companion object {
            private var saved: Draft? = null

            fun current(): Draft {
                val owner = CommunityClient.session.generation
                return saved?.takeIf { it.owner == owner } ?: Draft(owner).also { saved = it }
            }

            fun clear() { saved = null }
        }
    }

    companion object {
        /** 退出或登录失效时立即丢弃草稿（不等下次打开时再比对）。 */
        fun discardDraft() = Draft.clear()
    }
}
