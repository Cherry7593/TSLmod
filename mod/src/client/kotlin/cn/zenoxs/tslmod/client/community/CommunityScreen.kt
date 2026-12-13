package cn.zenoxs.tslmod.client.community

import cn.zenoxs.tslmod.community.ApiResult
import cn.zenoxs.tslmod.community.Author
import cn.zenoxs.tslmod.community.CommunityText
import cn.zenoxs.tslmod.community.CommunityTextLayout
import cn.zenoxs.tslmod.community.ImageRef
import cn.zenoxs.tslmod.community.PagedList
import cn.zenoxs.tslmod.community.Post
import cn.zenoxs.tslmod.community.PostKindTag
import cn.zenoxs.tslmod.community.SmoothScroll
import cn.zenoxs.tslmod.community.RequestScope
import cn.zenoxs.tslmod.community.UiText
import com.mojang.blaze3d.platform.InputConstants
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.CompletableFuture
import kotlin.math.max
import kotlin.math.min
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
//? if >=26.1 {
import net.minecraft.client.gui.GuiGraphicsExtractor as Gfx
//?} else {
/*import net.minecraft.client.gui.GuiGraphics as Gfx
*///?}

/**
 * 社区各界面的公共底座：自绘（即时模式）按钮与点击区、请求作用域、轻提示、头像与图片格子。
 *
 * 界面之间是一条链：首页 → 详情 → 大图……打开子界面时父界面保持存活（请求继续，回来时状态还在）；
 * 返回时只结束自己；被游戏直接关掉（断线、死亡等）时整条链一起结束。结束即取消全部未完成请求，
 * 离开整个社区时释放图片纹理。
 */
internal abstract class CommunityScreen(protected val parentScreen: Screen?) : Screen(Component.translatable(CommunityText.TITLE)) {
    protected class Box(val x: Int, val y: Int, val w: Int, val h: Int) {
        val right get() = x + w
        val bottom get() = y + h
        fun contains(mx: Double, my: Double) = mx >= x && my >= y && mx < right && my < bottom
        fun contains(mx: Int, my: Int) = contains(mx.toDouble(), my.toDouble())
    }

    protected enum class Style { NORMAL, PRIMARY, DANGER, DISABLED }

    private class Hit(val box: Box, val action: () -> Unit)

    protected val scope = RequestScope()
    private val hits = ArrayList<Hit>()
    private var openingChild = false
    private var returning = false
    private var disposed = false
    private var toastText: String? = null
    private var toastColor = TEXT
    private var toastUntil = 0L
    /** 子类打开了模态层：底层不响应悬停与点击，点模态层外由 [onModalDismiss] 处理。 */
    protected var modal = false

    // ---- 子类实现 --------------------------------------------------------------------------------

    /** 画底层内容（在原版控件之前）。 */
    protected abstract fun drawContent(g: CommunityGfx, mx: Int, my: Int)

    /** 画浮层（在原版控件之后）：下拉菜单、确认框等。 */
    protected open fun drawOverlay(g: CommunityGfx, mx: Int, my: Int) {}

    /** 提示条所在的面板。 */
    protected abstract fun panelBox(): Box

    protected open fun onModalDismiss() { modal = false }

    /** 界面结束（关闭或整条链结束）：取消轮询等。请求作用域由底座统一取消。 */
    protected open fun onDispose() {}

    /** 首页回到未登录状态时调用。 */
    open fun onSignedOut() {}

    // ---- 渲染 ------------------------------------------------------------------------------------

    //? if >=26.1 {
    override fun extractRenderState(graphics: Gfx, mouseX: Int, mouseY: Int, partialTick: Float) {
        val g = CommunityGfx(graphics, font)
        beginFrame(g, mouseX, mouseY)
        super.extractRenderState(graphics, mouseX, mouseY, partialTick)
        endFrame(g, mouseX, mouseY)
    }
    //?} else {
    /*override fun render(graphics: Gfx, mouseX: Int, mouseY: Int, partialTick: Float) {
        val g = CommunityGfx(graphics, font)
        beginFrame(g, mouseX, mouseY)
        super.render(graphics, mouseX, mouseY, partialTick)
        endFrame(g, mouseX, mouseY)
    }
    *///?}

    private fun beginFrame(g: CommunityGfx, mx: Int, my: Int) {
        hits.clear()
        val wasModal = modal
        drawContent(g, if (wasModal) -1 else mx, if (wasModal) -1 else my)
    }

    private fun endFrame(g: CommunityGfx, mx: Int, my: Int) {
        if (modal) hits.clear()
        drawOverlay(g, mx, my)
        drawToast(g)
    }

    private fun drawToast(g: CommunityGfx) {
        val text = toastText ?: return
        if (System.currentTimeMillis() > toastUntil) { toastText = null; return }
        val p = panelBox()
        val lines = wrap(text, max(40, p.w - 40)).take(3)
        val w = lines.maxOf(g::width) + 16
        val h = lines.size * LINE + 8
        val x = p.x + (p.w - w) / 2
        val y = p.bottom - h - 8
        g.fill(x, y, x + w, y + h, TOAST_BG)
        g.border(x, y, x + w, y + h, withAlpha(toastColor, 0x90))
        lines.forEachIndexed { i, line -> g.text(line, x + (w - g.width(line)) / 2, y + 5 + i * LINE, toastColor) }
    }

    override fun isPauseScreen() = true

    // ---- 输入 ------------------------------------------------------------------------------------

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (event.button() == InputConstants.MOUSE_BUTTON_LEFT) {
            hits.lastOrNull { it.box.contains(event.x(), event.y()) }?.let { it.action(); return true }
            if (modal) { onModalDismiss(); return true }
        } else if (modal) {
            return true
        }
        return super.mouseClicked(event, doubleClick)
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        if (event.isEscape && modal) { onModalDismiss(); return true }
        return super.keyPressed(event)
    }

    /** 注册一块可点区域（后注册的在上层）。 */
    protected fun clickable(x: Int, y: Int, w: Int, h: Int, action: () -> Unit) {
        if (w > 0 && h > 0) hits += Hit(Box(x, y, w, h), action)
    }

    /** 注册裁剪到 [clip] 内的可点区域（滚动列表里只有露出来的部分可点）。 */
    protected fun clickable(x: Int, y: Int, w: Int, h: Int, clip: Box, action: () -> Unit) {
        val x1 = max(x, clip.x); val y1 = max(y, clip.y); val x2 = min(x + w, clip.right); val y2 = min(y + h, clip.bottom)
        clickable(x1, y1, x2 - x1, y2 - y1, action)
    }

    // ---- 导航与请求 -------------------------------------------------------------------------------

    override fun init() {
        openingChild = false
        returning = false
        WIDTHS.clear()
    }

    protected fun openChild(child: CommunityScreen) {
        openingChild = true
        CommunityMc.setScreen(child)
    }

    protected fun back() {
        returning = true
        CommunityMc.setScreen(parentScreen)
    }

    /** 用 [next] 替换自己（同一个父界面）：只结束自己，不动父界面链。 */
    protected fun replaceWith(next: CommunityScreen) {
        returning = true
        CommunityMc.setScreen(next)
    }

    /** 走原版打开网址流程（按玩家设置弹确认框或直接开浏览器）；确认框关掉后回到本界面。 */
    protected fun openInBrowser(url: String) {
        val uri = try { URI(url) } catch (_: URISyntaxException) { return }
        openingChild = true
        CommunityLinkOpener.passThrough { clickUrlAction(minecraft, this, uri) }
        if (CommunityMc.screen() === this) openingChild = false
    }

    override fun onClose() = back()

    override fun removed() {
        super.removed()
        if (openingChild) return
        dispose()
        val parent = parentScreen as? CommunityScreen
        if (parent == null) CommunityTextures.releaseAll() else if (!returning) parent.disposeChain()
    }

    private fun dispose() {
        if (disposed) return
        disposed = true
        scope.cancel()
        onDispose()
    }

    private fun disposeChain() {
        dispose()
        (parentScreen as? CommunityScreen)?.disposeChain() ?: CommunityTextures.releaseAll()
    }

    /** 链头（社区首页）。 */
    protected fun root(): CommunityScreen {
        var s: CommunityScreen = this
        while (true) s = s.parentScreen as? CommunityScreen ?: return s
    }

    /** 直接回到链头：中间界面一并结束。 */
    protected fun backToRoot() {
        val root = root()
        if (root === this) return
        var s = parentScreen as? CommunityScreen
        while (s != null && s !== root) { s.dispose(); s = s.parentScreen as? CommunityScreen }
        dispose()
        openingChild = true // 自己已结束；不要在 removed() 里再处理父链
        CommunityMc.setScreen(root)
    }

    /** 请求完成后切回主线程回调；界面已结束则丢弃结果。 */
    protected fun <T> call(future: CompletableFuture<T>, done: (T) -> Unit) {
        scope.track(future)
        future.whenComplete { value, error ->
            if (error != null || scope.cancelled) return@whenComplete
            CommunityMc.mc.execute { if (!scope.cancelled) done(value) }
        }
    }

    /** 失败的统一处理：401 回到首页的未登录状态并提示；其余直接提示。 */
    protected fun fail(result: ApiResult<*>) {
        if (result is ApiResult.Failure && result.unauthorized) {
            // 同一次失效只处理一次；旧令牌迟到的 401（令牌没被清，或已经处理过）不再收起新界面
            val session = CommunityClient.session
            if (session.loggedIn || session.expiryCount == handledExpiry) return
            handledExpiry = session.expiryCount
            val root = root()
            // 可能是后台的父页请求先收到 401：从当前显示的那一页收起整条子页链
            val shown = CommunityMc.screen() as? CommunityScreen
            (if (shown != null && shown.root() === root) shown else this).backToRoot()
            root.onSignedOut()
            root.toast(UiText.key(CommunityText.ERROR_UNAUTHORIZED), WARN)
            return
        }
        toast(CommunityText.error(result), WARN)
    }

    fun toast(text: UiText, color: Int = TEXT) {
        toastText = CommunityMc.resolve(text)
        toastColor = color
        toastUntil = System.currentTimeMillis() + TOAST_MS
    }

    // ---- 排版与绘制工具 ---------------------------------------------------------------------------

    protected val charWidth: (Int) -> Int = { cp -> WIDTHS.getOrPut(cp) { font.width(String(Character.toChars(cp))) } }

    protected fun wrap(text: String, w: Int) = CommunityTextLayout.wrap(text, w, charWidth)
    protected fun ellipsize(text: String, w: Int) = CommunityTextLayout.ellipsize(text, w, charWidth)
    protected fun tr(key: String, vararg args: Any) = CommunityMc.tr(key, *args)

    protected fun panel(maxW: Int, maxH: Int): Box {
        val w = min(width - 12, maxW)
        val h = min(height - 12, maxH)
        return Box((width - w) / 2, (height - h) / 2, w, h)
    }

    protected fun drawPanel(g: CommunityGfx, p: Box) {
        g.fill(p.x, p.y, p.right, p.bottom, PANEL_BG)
        g.border(p.x, p.y, p.right, p.bottom, PANEL_EDGE)
    }

    /** 标题栏：金色竖条 + 标题。返回标题右端 x。 */
    protected fun drawTitle(g: CommunityGfx, p: Box, title: String, x: Int = p.x + 8): Int {
        g.fill(x, p.y + 7, x + 2, p.y + 16, ACCENT)
        val shown = ellipsize(title, p.w / 2)
        g.text(shown, x + 6, p.y + 8, TEXT)
        return x + 6 + g.width(shown)
    }

    protected fun buttonWidth(label: String) = font.width(label) + 14

    /** 自绘按钮；返回按钮宽度。 */
    protected fun button(
        g: CommunityGfx, x: Int, y: Int, label: String, mx: Int, my: Int,
        style: Style = Style.NORMAL, w: Int = buttonWidth(label), h: Int = BUTTON_H, clip: Box? = null, action: () -> Unit,
    ): Int {
        val enabled = style != Style.DISABLED
        val hovered = enabled && mx >= x && my >= y && mx < x + w && my < y + h && (clip == null || clip.contains(mx, my))
        val (bg, edge, fg) = when (style) {
            Style.NORMAL -> Triple(if (hovered) 0xFF3A3A3F.toInt() else 0xFF26262B.toInt(), 0x40FFFFFF, TEXT)
            Style.PRIMARY -> Triple(if (hovered) 0xFFFFDD88.toInt() else ACCENT, 0, 0xFF1B1B1F.toInt())
            Style.DANGER -> Triple(if (hovered) 0xFF4A2626.toInt() else 0xFF331D1D.toInt(), 0x90FF6B5E.toInt(), WARN)
            Style.DISABLED -> Triple(0xFF1E1E22.toInt(), 0x20FFFFFF, MUTED)
        }
        g.fill(x, y, x + w, y + h, bg)
        if (edge != 0) g.border(x, y, x + w, y + h, edge)
        val shown = ellipsize(label, w - 6)
        g.text(shown, x + (w - g.width(shown) + 1) / 2, y + (h - 8) / 2, fg)
        if (enabled) { if (clip != null) clickable(x, y, w, h, clip, action) else clickable(x, y, w, h, action) }
        return w
    }

    /** 文字链接；返回宽度。 */
    protected fun link(g: CommunityGfx, text: String, x: Int, y: Int, mx: Int, my: Int, color: Int = LINK, clip: Box? = null, action: () -> Unit): Int {
        val w = g.width(text)
        val hovered = mx >= x - 1 && my >= y - 2 && mx < x + w + 1 && my < y + LINE && (clip == null || clip.contains(mx, my))
        g.text(text, x, y, if (hovered) TEXT else color)
        if (hovered) g.fill(x, y + 9, x + w, y + 10, TEXT)
        if (clip != null) clickable(x - 1, y - 2, w + 2, LINE + 2, clip, action) else clickable(x - 1, y - 2, w + 2, LINE + 2, action)
        return w
    }

    protected fun avatar(g: CommunityGfx, author: Author, x: Int, y: Int, size: Int) {
        val entry = author.avatarUrl?.let(CommunityTextures::remote)
        if (entry is CommunityTextures.Entry.Ready) { g.blit(entry.id, x, y, size, size); return }
        val hue = (author.id.hashCode() and 0x7fffffff) % AVATAR_COLORS.size
        g.fill(x, y, x + size, y + size, AVATAR_COLORS[hue])
        if (size >= 10) {
            val initial = author.nickname.trim().takeIf { it.isNotEmpty() }?.let { String(Character.toChars(it.codePointAt(0))) } ?: "?"
            val shown = CommunityTextLayout.clean(initial)
            g.text(shown, x + (size - g.width(shown) + 1) / 2, y + (size - 8) / 2, TEXT)
        }
    }

    /** 图片格子：铺满裁切（cover）；加载中 / 失败显示占位文字。 */
    protected fun imageCell(g: CommunityGfx, url: String, x: Int, y: Int, w: Int, h: Int) {
        g.fill(x, y, x + w, y + h, PLACEHOLDER)
        when (val entry = CommunityTextures.remote(url)) {
            is CommunityTextures.Entry.Ready -> cover(g, entry, x, y, w, h)
            CommunityTextures.Entry.Loading -> centered(g, tr(CommunityText.LOADING), x, y, w, h, MUTED)
            CommunityTextures.Entry.Failed -> centered(g, tr(CommunityText.IMAGE_FAILED), x, y, w, h, MUTED)
        }
    }

    /** 铺满裁切：保持比例，多出的部分从两侧（或上下）均匀裁掉。 */
    protected fun cover(g: CommunityGfx, entry: CommunityTextures.Entry.Ready, x: Int, y: Int, w: Int, h: Int) {
        val ta = entry.width.toFloat() / entry.height
        val ca = w.toFloat() / h
        if (ta > ca) { val u0 = (1 - ca / ta) / 2; g.blit(entry.id, x, y, w, h, u0, 1 - u0, 0f, 1f) }
        else { val v0 = (1 - ta / ca) / 2; g.blit(entry.id, x, y, w, h, 0f, 1f, v0, 1 - v0) }
    }

    protected fun centered(g: CommunityGfx, text: String, x: Int, y: Int, w: Int, h: Int, color: Int) {
        if (h < 9) return
        val shown = ellipsize(text, w - 4)
        g.text(shown, x + (w - g.width(shown)) / 2, y + (h - 8) / 2, color)
    }

    /** 帖子 / 评论里的缩略图网格：最多 [maxShown] 格，超出的数量叠在最后一格上（「+N」）。返回网格高度。 */
    protected fun imageGrid(
        g: CommunityGfx, images: List<ImageRef>, x: Int, y: Int, w: Int, clip: Box, mx: Int, my: Int,
        maxShown: Int = 3, cellMax: Int = 96, onOpen: (Int) -> Unit,
    ): Int {
        if (images.isEmpty()) return 0
        val cell = min(cellMax, (w - GAP * 2) / 3)
        val shown = min(images.size, maxShown)
        for (i in 0 until shown) {
            val cx = x + i * (cell + GAP)
            if (y + cell >= clip.y && y <= clip.bottom) {
                imageCell(g, images[i].thumb, cx, y, cell, cell)
                val extra = images.size - shown
                if (i == shown - 1 && extra > 0) {
                    g.fill(cx, y, cx + cell, y + cell, 0x99000000.toInt())
                    val more = "+$extra"
                    g.text(more, cx + (cell - g.width(more)) / 2, y + (cell - 8) / 2, TEXT)
                }
                if (mx >= cx && my >= y && mx < cx + cell && my < y + cell && clip.contains(mx, my)) g.border(cx, y, cx + cell, y + cell, 0x90FFFFFF.toInt())
                clickable(cx, y, cell, cell, clip) { onOpen(i) }
            }
        }
        return cell
    }

    protected fun gridHeight(images: List<ImageRef>, w: Int, cellMax: Int = 96) = if (images.isEmpty()) 0 else min(cellMax, (w - GAP * 2) / 3)

    /** 点赞按钮 + 评论数。 */
    protected fun likeRow(g: CommunityGfx, post: Post, x: Int, y: Int, clip: Box, mx: Int, my: Int, toggle: () -> Unit) {
        val label = "${tr(if (post.likedByMe) CommunityText.LIKED else CommunityText.LIKE)} ${post.likeCount}"
        val w = g.width(label) + 10
        val hovered = mx >= x && my >= y && mx < x + w && my < y + CHIP_H && clip.contains(mx, my)
        g.fill(x, y, x + w, y + CHIP_H, if (hovered) 0xFF3A3A3F.toInt() else 0xFF26262B.toInt())
        g.text(label, x + 5, y + 3, if (post.likedByMe) LIKED else SOFT)
        clickable(x, y, w, CHIP_H, clip, toggle)
        g.text(tr(CommunityText.COMMENTS, post.commentCount), x + w + 8, y + 3, DIM)
    }

    /**
     * 分页列表底栏：加载中 / 出错 + 重试 / 空列表文案 / 到底文案 / 「加载更多」。
     * [load] 的参数表示是否从头加载（首屏出错后重试要从头来）。
     */
    protected fun pageFooter(
        g: CommunityGfx, list: PagedList<*>, clip: Box, x: Int, y: Int, w: Int, mx: Int, my: Int,
        emptyText: String, endText: String?, load: (reset: Boolean) -> Unit,
    ) {
        val label = tr(CommunityText.LOAD_MORE)
        val by = y + (FOOTER_H - BUTTON_H) / 2
        val buttonVisible = by + BUTTON_H > clip.y && by < clip.bottom
        val error = list.error
        when {
            list.loading -> centered(g, tr(CommunityText.LOADING), x, y, w, FOOTER_H, DIM)
            error != null -> {
                val text = ellipsize(CommunityMc.resolve(error), w - buttonWidth(label) - 12)
                val sx = x + (w - g.width(text) - 8 - buttonWidth(label)) / 2
                g.text(text, sx, by + 4, WARN)
                if (buttonVisible) button(g, sx + g.width(text) + 8, by, label, mx, my, clip = clip) { list.clearError(); load(!list.loaded) }
            }
            list.loaded && list.items.isEmpty() -> centered(g, emptyText, x, y, w, FOOTER_H, DIM)
            list.canLoadMore -> if (buttonVisible) button(g, x + (w - buttonWidth(label)) / 2, by, label, mx, my, clip = clip) { load(false) }
            list.exhausted && endText != null -> centered(g, endText, x, y, w, FOOTER_H, MUTED)
        }
    }

    /** 每帧推进一个平滑滚动区域：按内容高度夹紧范围、按时间逼近目标，返回本帧的滚动偏移。 */
    protected fun scrollFrame(scroll: SmoothScroll, area: Box, contentH: Int): Int {
        scroll.setMax((contentH - area.h).toDouble())
        scroll.update(System.currentTimeMillis())
        return scroll.offset
    }

    /** 滚轮一格（向上为正）换算成目标位移。 */
    protected fun wheel(scroll: SmoothScroll, scrollY: Double) = scroll.scrollBy(-scrollY * SmoothScroll.WHEEL_STEP)

    /** 帖子类型小标签（圆角色块）；动态与未知类型不画，返回 0。 */
    protected fun kindTagWidth(kind: String) = PostKindTag.of(kind)?.let { font.width(tr(it.labelKey)) + 8 } ?: 0

    protected fun kindTag(g: CommunityGfx, kind: String, x: Int, y: Int): Int {
        val tag = PostKindTag.of(kind) ?: return 0
        val label = tr(tag.labelKey)
        val w = g.width(label) + 8
        val color = when (tag) {
            PostKindTag.COMMISSION -> 0xFFFFA05A.toInt()
            PostKindTag.COLLECTION -> OK
            PostKindTag.RECORD -> 0xFFC8A8FF.toInt()
            PostKindTag.THREAD -> LINK
        }
        val bg = withAlpha(color, if (tag.warm) 0x55 else 0x33)
        g.fill(x + 1, y, x + w - 1, y + 11, bg)
        g.fill(x, y + 1, x + 1, y + 10, bg)
        g.fill(x + w - 1, y + 1, x + w, y + 10, bg)
        g.text(label, x + 4, y + 2, color)
        return w
    }

    /** 竖向滚动条。 */
    protected fun scrollbar(g: CommunityGfx, area: Box, scroll: Int, content: Int) {
        if (content <= area.h) return
        val barH = max(16, area.h * area.h / content)
        val y = area.y + ((area.h - barH).toLong() * scroll / (content - area.h)).toInt()
        g.fill(area.right - 3, area.y, area.right - 1, area.bottom, 0x20FFFFFF)
        g.fill(area.right - 3, y, area.right - 1, y + barH, 0x80FFFFFF.toInt())
    }

    companion object {
        private val WIDTHS = HashMap<Int, Int>()
        /** 已处理过的「登录已失效」事件编号（见 CommunitySession.expiryCount）。 */
        private var handledExpiry = 0L
        const val LINE = 10
        const val BUTTON_H = 16
        const val GAP = 3
        const val CHIP_H = 14
        const val FOOTER_H = 30
        private const val TOAST_MS = 3500L

        const val PANEL_BG = 0xF0121216.toInt()
        const val PANEL_EDGE = 0x50FFFFFF
        const val CARD_BG = 0xFF1A1A1F.toInt()
        const val CARD_HOVER = 0xFF222228.toInt()
        const val PLACEHOLDER = 0xFF26262B.toInt()
        const val TOAST_BG = 0xF0101014.toInt()
        const val TEXT = 0xFFFFFFFF.toInt()
        const val SOFT = 0xFFC8C8C8.toInt()
        const val DIM = 0xFF9A9AA0.toInt()
        const val MUTED = 0xFF6E6E74.toInt()
        const val ACCENT = 0xFFFFCC55.toInt()
        const val LINK = 0xFF8CC8FF.toInt()
        const val WARN = 0xFFFF7B6E.toInt()
        const val OK = 0xFF97DEAD.toInt()
        const val LIKED = 0xFFFF7BA6.toInt()
        private val AVATAR_COLORS = intArrayOf(0xFF4E6E8E.toInt(), 0xFF6E5A8E.toInt(), 0xFF5A8E6E.toInt(), 0xFF8E6E4E.toInt(), 0xFF8E4E5E.toInt())

        fun withAlpha(argb: Int, alpha: Int) = (alpha shl 24) or (argb and 0xFFFFFF)
    }
}
