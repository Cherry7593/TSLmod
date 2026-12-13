package cn.zenoxs.tslmod.client.community

import cn.zenoxs.tslmod.community.ApiResult
import cn.zenoxs.tslmod.community.Author
import cn.zenoxs.tslmod.community.Comment
import cn.zenoxs.tslmod.community.CommunityText
import cn.zenoxs.tslmod.community.ImageRef
import cn.zenoxs.tslmod.community.PagedList
import cn.zenoxs.tslmod.community.Post
import cn.zenoxs.tslmod.community.RequestIds
import cn.zenoxs.tslmod.community.SmoothScroll
import cn.zenoxs.tslmod.community.SubmitKey
import cn.zenoxs.tslmod.community.UiText
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.network.chat.Component

/**
 * 帖子详情：全文、全部图片、点赞、评论楼（一级 + 至多 3 条楼内回复）与底部评论框。
 *
 * 从首页卡片进来时带着卡片数据（[feed] 非空，计数回传给首页）；从聊天链接进来时只有 id（[standalone]），
 * 先显示加载中，失败时显示错误（404 用接口给的中文 message）并提供「用浏览器打开」原链接。
 */
internal class CommunityPostScreen(
    parent: Screen?,
    private var post: Post,
    private val feed: CommunityFeedScreen?,
    private val sourceUrl: String? = null,
) : CommunityScreen(parent) {
    /** 是否已有可显示的帖子内容（首页卡片带来的，或详情接口已返回）。 */
    private var loaded = feed != null
    private var loadError: UiText? = null
    /** 错误页排版缓存（按文案与宽度），不在每帧对整段消息换行。 */
    private var errorLines: Pair<Pair<UiText, Int>, List<String>>? = null
    private val api get() = CommunityClient.api
    private val comments = PagedList<Comment> { it.id }
    private val submitKey = SubmitKey { RequestIds.generate("c") }
    private var initialized = false
    private val scroll = SmoothScroll()
    private var draft = ""
    private var replyTo: Comment? = null
    private var sending = false
    private var liking = false
    private lateinit var input: EditBox

    private sealed class Row(val h: Int) {
        class Header : Row(AVATAR + 6)
        class Line(val text: String, val color: Int) : Row(LINE)
        class Space(h: Int) : Row(h)
        class Images(val images: List<ImageRef>, val cell: Int, val rows: Int) : Row(rows * cell + (rows - 1) * GAP + 4)
        class Actions : Row(CHIP_H + 8)
        class Divider : Row(9)
        class Reply(val comment: Comment, val depth: Int, val lines: List<String>, val gridH: Int, h: Int) : Row(h)
        class MoreReplies : Row(LINE + 4)
        class Footer : Row(FOOTER_H)
    }

    private var rows: List<Row> = emptyList()
    private var rowsKey: Any? = null

    override fun panelBox() = panel(480, 2000)

    private fun maxLength() = if (post.kind == "thread" && replyTo == null) 5000 else 500

    override fun init() {
        super.init()
        input = EditBox(font, 0, 0, 100, 18, Component.translatable(CommunityText.COMMENT_PLACEHOLDER))
        input.setHint(Component.translatable(CommunityText.COMMENT_PLACEHOLDER))
        input.setMaxLength(maxLength())
        input.value = draft
        input.setResponder { draft = it }
        input.visible = loaded
        addRenderableWidget(input)
        layoutBar()
        if (initialized) return
        initialized = true
        loadPost()
        // 已有卡片数据时评论与全文并行加载；只有 id 时等帖子确认可见再拉评论
        if (loaded) loadComments(reset = true)
    }

    // ---- 数据 ------------------------------------------------------------------------------------

    private fun loadPost() {
        call(api.post(post.id)) { result ->
            when {
                result is ApiResult.Ok -> {
                    val first = !loaded
                    post = result.data.copy(pinned = post.pinned)
                    loaded = true; loadError = null; rowsKey = null
                    input.visible = true
                    // 占位时按动态设的 500 字上限，拿到真实帖型（长帖一级回复 5000 字）后重设
                    input.setMaxLength(maxLength())
                    syncFeed()
                    if (first) loadComments(reset = true)
                }
                result is ApiResult.Failure && result.notFound && feed != null -> {
                    feed.removePost(post.id)
                    feed.toast(CommunityText.error(result), WARN)
                    back()
                }
                result is ApiResult.Failure && result.unauthorized -> fail(result)
                !loaded -> loadError = CommunityText.error(result)
                else -> fail(result)
            }
        }
    }

    private fun loadComments(reset: Boolean) {
        val request = comments.begin(reset) ?: return
        call(api.comments(post.id, request.cursor)) { result ->
            when (result) {
                is ApiResult.Ok -> comments.onPage(request, result.data)
                else -> {
                    comments.onError(request, CommunityText.error(result))
                    if (result is ApiResult.Failure && result.unauthorized) fail(result)
                }
            }
        }
    }

    /** 首页卡片只同步计数与点赞状态（保留它的截断正文与置顶标记）。 */
    private fun syncFeed() { feed?.syncCounts(post) }

    private fun toggleLike() {
        if (liking) return
        liking = true
        val before = post
        val target = !before.likedByMe
        post = before.copy(likedByMe = target, likeCount = max(0, before.likeCount + if (target) 1 else -1))
        call(api.like(before.id, target)) { result ->
            liking = false
            when {
                result is ApiResult.Ok -> post = post.copy(likedByMe = result.data.liked, likeCount = result.data.likeCount)
                result is ApiResult.Failure && result.notFound -> { feed?.removePost(before.id); fail(result); post = before }
                else -> { post = before; fail(result) }
            }
            syncFeed()
        }
    }

    private fun send() {
        val content = draft.trim()
        if (sending || content.isEmpty()) return
        val replyId = replyTo?.id
        val requestId = submitKey.idFor(Triple(post.id, content, replyId))
        sending = true
        call(api.comment(post.id, content, replyId, requestId)) { result ->
            sending = false
            when (result) {
                is ApiResult.Ok -> {
                    submitKey.settle()
                    draft = ""; input.value = ""
                    setReply(null)
                    post = post.copy(commentCount = post.commentCount + 1)
                    syncFeed()
                    toast(UiText.key(CommunityText.COMMENT_SENT), OK)
                    loadComments(reset = true)
                }
                is ApiResult.Failure -> {
                    // 服务端明确拒绝：内容要改了再发，下次用新编号；限频与 5xx 可以原样重试
                    if (result.status in 400..499 && !result.rateLimited) submitKey.settle()
                    fail(result)
                }
                is ApiResult.NetworkError -> fail(result)
            }
        }
    }

    private fun setReply(comment: Comment?) {
        replyTo = comment
        input.setMaxLength(maxLength())
        layoutBar()
        if (comment != null) { setFocused(input); input.isFocused = true }
    }

    // ---- 布局 ------------------------------------------------------------------------------------

    private fun barTop(p: Box) = p.bottom - 6 - 18 - if (replyTo != null) 14 else 0

    private fun layoutBar() {
        val p = panelBox()
        val send = tr(CommunityText.SEND)
        input.x = p.x + 8
        input.y = p.bottom - 6 - 18
        input.width = p.w - 16 - buttonWidth(send) - 4
    }

    private fun buildRows(w: Int): List<Row> {
        val key = Triple(w, comments.version, post)
        if (key == rowsKey) return rows
        val out = ArrayList<Row>()
        out += Row.Header()
        post.title?.takeIf { it.isNotBlank() }?.let { t -> wrap(t, w).forEach { out += Row.Line(it, ACCENT) }; out += Row.Space(3) }
        if (post.content.isNotBlank()) wrap(post.content, w).forEach { out += Row.Line(it, SOFT) }
        if (post.images.isNotEmpty()) {
            val cell = min(140, (w - GAP * 2) / 3)
            out += Row.Space(4)
            out += Row.Images(post.images, cell, (post.images.size + 2) / 3)
        }
        out += Row.Space(4)
        out += Row.Actions()
        out += Row.Divider()
        for (c in comments.items) {
            out += reply(c, 0, w)
            c.replies.forEach { out += reply(it, 1, w) }
            if (c.replyCount > c.replies.size) out += Row.MoreReplies()
        }
        out += Row.Footer()
        rows = out
        rowsKey = key
        return out
    }

    private fun reply(c: Comment, depth: Int, w: Int): Row.Reply {
        val inner = w - depth * INDENT - COMMENT_AVATAR - 4
        val lines = if (c.removed) listOf(tr(CommunityText.COMMENT_REMOVED)) else if (c.content.isBlank()) emptyList() else wrap(c.content, inner)
        val gridH = if (c.removed) 0 else gridHeight(c.images, inner, 60)
        val h = 13 + lines.size * LINE + (if (gridH > 0) gridH + 3 else 0) + 6
        return Row.Reply(c, depth, lines, gridH, h)
    }

    // ---- 绘制 ------------------------------------------------------------------------------------

    override fun drawContent(g: CommunityGfx, mx: Int, my: Int) {
        val p = panelBox()
        drawPanel(g, p)
        val backLabel = tr("gui.back")
        val bw = button(g, p.x + 6, p.y + 4, backLabel, mx, my) { back() }
        drawTitle(g, p, post.title?.takeIf { it.isNotBlank() } ?: tr(CommunityText.TITLE), p.x + 6 + bw + 4)
        g.fill(p.x + 1, p.y + 24, p.right - 1, p.y + 25, 0x18FFFFFF)
        if (!loaded) { drawPending(g, p, mx, my); return }

        val top = p.y + 28
        val bar = barTop(p)
        val area = Box(p.x + 8, top, p.w - 16, bar - 4 - top)
        val laid = buildRows(area.w - 6)
        val contentH = laid.sumOf { it.h }
        val offset = scrollFrame(scroll, area, contentH)
        if (comments.canLoadMore && scroll.nearEnd(60.0)) loadComments(reset = false)

        g.scissor(area.x, area.y, area.right, area.bottom)
        try {
            var y = area.y - offset
            val now = System.currentTimeMillis()
            for (row in laid) {
                if (y + row.h >= area.y && y <= area.bottom) drawRow(g, row, area, y, mx, my, now)
                y += row.h
            }
        } finally {
            g.endScissor()
        }
        scrollbar(g, area, offset, contentH)
        drawBar(g, p, bar, mx, my)
    }

    /** 只有 id、详情还没拿到：加载中，或错误 + 「用浏览器打开」。 */
    private fun drawPending(g: CommunityGfx, p: Box, mx: Int, my: Int) {
        val error = loadError
        if (error == null) { centered(g, tr(CommunityText.LOADING), p.x, p.y + 28, p.w, p.h - 34, DIM); return }
        val lines = errorLines(error, p.w - 32)
        val label = tr(CommunityText.OPEN_IN_BROWSER)
        var y = p.y + 28 + max(8, (p.h - 34 - lines.size * LINE - 10 - BUTTON_H) / 2)
        for (line in lines) { g.text(line, p.x + (p.w - g.width(line)) / 2, y, WARN); y += LINE }
        val url = sourceUrl ?: "${CommunityClient.baseUrl}/community/${post.id}"
        val bw = min(buttonWidth(label), p.w - 16)
        button(g, p.x + (p.w - bw) / 2, y + 10, label, mx, my, w = bw) { openInBrowser(url) }
    }

    /** 最多四行；只截取开头一段去换行（接口消息可能很长），截断时末行加省略号。 */
    private fun errorLines(error: UiText, width: Int): List<String> {
        errorLines?.let { (key, lines) -> if (key == error to width) return lines }
        val all = wrap(CommunityMc.resolve(error).take(MAX_ERROR_CHARS), width)
        val lines = if (all.size <= MAX_ERROR_LINES) all else all.take(MAX_ERROR_LINES - 1) + ellipsize(all[MAX_ERROR_LINES - 1] + "…", width)
        errorLines = (error to width) to lines
        return lines
    }

    override fun onSignedOut() {
        // 从聊天链接直接打开、令牌已失效：换成登录页，登录后回到这条帖子
        if (feed == null) {
            val login = CommunityLoginScreen(parentScreen) { standalone(parentScreen, post.id, sourceUrl) }
            login.toast(UiText.key(CommunityText.ERROR_UNAUTHORIZED), WARN) // 让玩家在登录页上看到换页原因
            replaceWith(login)
        }
    }

    private fun drawRow(g: CommunityGfx, row: Row, area: Box, y: Int, mx: Int, my: Int, now: Long) {
        val x = area.x
        val w = area.w - 6
        when (row) {
            is Row.Header -> {
                avatar(g, post.author, x, y, AVATAR)
                val time = " · " + CommunityMc.resolve(CommunityText.relativeTime(post.createdAt, now, ZoneId.systemDefault()))
                val tagW = kindTagWidth(post.kind)
                val name = ellipsize(post.author.nickname, max(0, w - AVATAR - 4 - g.width(time) - (if (tagW > 0) tagW + 4 else 0)))
                g.text(name, x + AVATAR + 4, y + 4, TEXT)
                g.text(time, x + AVATAR + 4 + g.width(name), y + 4, DIM)
                kindTag(g, post.kind, x + AVATAR + 4 + g.width(name) + g.width(time) + 4, y + 2)
            }
            is Row.Line -> g.text(row.text, x, y, row.color)
            is Row.Space -> {}
            is Row.Divider -> g.fill(x, y + 4, x + w, y + 5, 0x18FFFFFF)
            is Row.Images -> row.images.forEachIndexed { i, image ->
                val cx = x + (i % 3) * (row.cell + GAP)
                val cy = y + (i / 3) * (row.cell + GAP)
                if (cy + row.cell >= area.y && cy <= area.bottom) {
                    imageCell(g, image.thumb, cx, cy, row.cell, row.cell)
                    clickable(cx, cy, row.cell, row.cell, area) { openChild(CommunityImageViewer(this, post.images, i)) }
                }
            }
            is Row.Actions -> likeRow(g, post, x, y, area, mx, my) { toggleLike() }
            is Row.Reply -> drawReply(g, row, area, x + row.depth * INDENT, y, w - row.depth * INDENT, mx, my, now)
            is Row.MoreReplies -> link(g, tr(CommunityText.MORE_REPLIES), x + INDENT + COMMENT_AVATAR + 4, y + 1, mx, my, clip = area) {
                CommunityMc.openUri("${CommunityClient.baseUrl}/community/${post.id}")
            }
            is Row.Footer -> pageFooter(g, comments, area, x, y, w, mx, my, tr(CommunityText.NO_COMMENTS), null) { loadComments(it) }
        }
    }

    private fun drawReply(g: CommunityGfx, row: Row.Reply, area: Box, x: Int, y: Int, w: Int, mx: Int, my: Int, now: Long) {
        val c = row.comment
        avatar(g, c.author, x, y, COMMENT_AVATAR)
        val tx = x + COMMENT_AVATAR + 4
        val inner = w - COMMENT_AVATAR - 4
        val replyLabel = tr(CommunityText.REPLY)
        val replyW = if (c.removed) 0 else g.width(replyLabel) + 6
        val target = c.replyTo?.takeIf { row.depth > 0 }?.let { " " + tr(CommunityText.REPLY_TO, it.nickname) } ?: ""
        val time = " · " + CommunityMc.resolve(CommunityText.relativeTime(c.createdAt, now, ZoneId.systemDefault()))
        val floor = c.floorNumber?.let { "#$it " } ?: ""
        val name = ellipsize(floor + c.author.nickname, max(0, inner - replyW - g.width(time) - min(g.width(target), inner / 3)))
        var cx = tx
        g.text(name, cx, y + 2, TEXT); cx += g.width(name)
        val targetShown = ellipsize(target, max(0, inner - replyW - g.width(time) - (cx - tx)))
        g.text(targetShown, cx, y + 2, DIM); cx += g.width(targetShown)
        g.text(ellipsize(time, max(0, tx + inner - replyW - cx)), cx, y + 2, MUTED)
        if (!c.removed) link(g, replyLabel, tx + inner - replyW + 6, y + 2, mx, my, DIM, area) { setReply(c) }
        var ly = y + 13
        for (line in row.lines) { g.text(line, tx, ly, if (c.removed) MUTED else SOFT); ly += LINE }
        if (row.gridH > 0) {
            imageGrid(g, c.images, tx, ly + 3, inner, area, mx, my, cellMax = 60) { i -> openChild(CommunityImageViewer(this, c.images, i)) }
        }
    }

    private fun drawBar(g: CommunityGfx, p: Box, top: Int, mx: Int, my: Int) {
        g.fill(p.x + 1, top - 3, p.right - 1, top - 2, 0x18FFFFFF)
        replyTo?.let { target ->
            val cancel = tr(CommunityText.CANCEL_REPLY)
            val text = ellipsize(tr(CommunityText.REPLY_TO, target.author.nickname), p.w - 24 - g.width(cancel))
            g.text(text, p.x + 8, top + 2, DIM)
            link(g, cancel, p.right - 8 - g.width(cancel), top + 2, mx, my) { setReply(null) }
        }
        val send = tr(CommunityText.SEND)
        val style = if (sending || draft.isBlank()) Style.DISABLED else Style.PRIMARY
        button(g, p.right - 8 - buttonWidth(send), p.bottom - 6 - 18, send, mx, my, style, h = 18) { send() }
    }

    // ---- 输入 ------------------------------------------------------------------------------------

    override fun keyPressed(event: KeyEvent): Boolean {
        if (!modal && loaded && input.isFocused && event.isConfirmation) { send(); return true }
        return super.keyPressed(event)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        wheel(scroll, scrollY)
        return true
    }

    companion object {
        /** 只凭帖子 id 打开（聊天链接）：先显示加载中，详情返回后再展示。 */
        fun standalone(parent: Screen?, id: String, sourceUrl: String?) = CommunityPostScreen(
            parent, Post(id, "moment", null, Author("", "", null, null), "", false, emptyList(), 0, 0, false, false, ""), null, sourceUrl,
        )

        private const val AVATAR = 16
        private const val MAX_ERROR_LINES = 4
        private const val MAX_ERROR_CHARS = 400
        private const val COMMENT_AVATAR = 12
        private const val INDENT = 16
    }
}
