package cn.zenoxs.tslmod.client.community

import cn.zenoxs.tslmod.community.ApiResult
import cn.zenoxs.tslmod.community.Author
import cn.zenoxs.tslmod.community.CommunityText
import cn.zenoxs.tslmod.community.CommunityTextLayout
import cn.zenoxs.tslmod.community.FeedChannel
import cn.zenoxs.tslmod.community.PagedList
import cn.zenoxs.tslmod.community.Post
import cn.zenoxs.tslmod.community.SmoothScroll
import cn.zenoxs.tslmod.community.UiText
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min
import net.minecraft.client.gui.screens.Screen

/** 社区首页：频道切换、账号菜单、可滚动的帖子卡片流（自动翻页）、发动态入口。 */
internal class CommunityFeedScreen(parent: Screen?) : CommunityScreen(parent) {
    private val session get() = CommunityClient.session
    private val api get() = CommunityClient.api
    private var channel = FeedChannel.ALL
    private val posts = PagedList<Post> { it.id }
    private val scroll = SmoothScroll()
    private var initialized = false
    private var accountMenu = false
    private var confirmLogout = false
    private var loggingOut = false
    private val liking = HashSet<String>()

    private class Card(val post: Post, val height: Int, val title: List<String>, val content: List<String>, val expand: Boolean, val gridH: Int)
    private var cards: List<Card> = emptyList()
    private var cardsKey: Pair<Int, Int>? = null
    private var accountChip: Box? = null

    override fun init() {
        super.init()
        if (initialized) return
        initialized = true
        if (session.loggedIn) loadMe()
    }

    override fun panelBox() = panel(480, 2000)

    // ---- 数据 ------------------------------------------------------------------------------------

    private fun loadMe() {
        val gen = session.generation
        call(api.me()) { result ->
            when (result) {
                is ApiResult.Ok -> session.updateMe(gen, result.data)
                else -> fail(result)
            }
        }
    }

    private fun refresh() {
        scroll.jumpTo(0.0)
        load(reset = true)
    }

    private fun load(reset: Boolean) {
        val request = posts.begin(reset) ?: return
        call(api.feed(channel, request.cursor)) { result ->
            when (result) {
                is ApiResult.Ok -> posts.onPage(request, result.data)
                else -> {
                    posts.onError(request, CommunityText.error(result))
                    if (result is ApiResult.Failure && result.unauthorized) fail(result)
                }
            }
        }
    }

    fun updatePost(post: Post) = posts.update(post.id) { post }

    /** 详情页回传：只同步点赞与评论计数，保留卡片上的截断正文与置顶标记。 */
    fun syncCounts(post: Post) = posts.update(post.id) {
        it.copy(likedByMe = post.likedByMe, likeCount = post.likeCount, commentCount = post.commentCount)
    }
    fun removePost(id: String) = posts.remove(id)

    fun onSignedIn(user: Author) {
        toast(UiText.key(CommunityText.LOGIN_SUCCESS, user.nickname), OK)
        loadMe()
        refresh()
    }

    fun onPublished() {
        toast(UiText.key(CommunityText.PUBLISHED), OK)
        refresh()
    }

    override fun onSignedOut() {
        CommunityComposeScreen.discardDraft()
        posts.clear()
        accountMenu = false; confirmLogout = false; modal = false
        initialized = true
    }

    private fun toggleLike(post: Post) {
        if (!liking.add(post.id)) return
        val target = !post.likedByMe
        updatePost(post.copy(likedByMe = target, likeCount = max(0, post.likeCount + if (target) 1 else -1)))
        call(api.like(post.id, target)) { result ->
            liking.remove(post.id)
            when {
                result is ApiResult.Ok -> updatePost(post.copy(likedByMe = result.data.liked, likeCount = result.data.likeCount))
                result is ApiResult.Failure && result.notFound -> { removePost(post.id); fail(result) }
                else -> { updatePost(post); fail(result) }
            }
        }
    }

    private fun logout() {
        if (loggingOut) return
        loggingOut = true
        confirmLogout = false; modal = false
        call(session.logout(api)) { removed ->
            loggingOut = false
            onSignedOut()
            // 本地令牌文件没删掉：重启后会读回来，必须告诉玩家
            if (!removed) toast(UiText.key(CommunityText.ERROR_GENERIC), WARN)
        }
    }

    // ---- 布局 ------------------------------------------------------------------------------------

    private fun layoutCards(cardW: Int): List<Card> {
        val key = cardW to posts.version
        if (key == cardsKey) return cards
        val inner = cardW - PAD * 2
        cards = posts.items.map { post ->
            var h = PAD + AVATAR + 4
            val title = post.title?.takeIf { it.isNotBlank() }?.let { t ->
                val (lines, more) = CommunityTextLayout.clamp(wrap(t, inner), 2)
                if (more) lines.dropLast(1) + ellipsize(lines.last() + "…", inner) else lines
            } ?: emptyList()
            if (title.isNotEmpty()) h += title.size * LINE + 2
            val (content, folded) = if (post.content.isBlank()) emptyList<String>() to false else CommunityTextLayout.clamp(wrap(post.content, inner), MAX_LINES)
            h += content.size * LINE
            val expand = folded || post.contentTruncated
            if (expand) h += LINE + 2
            val gridH = gridHeight(post.images, inner)
            if (gridH > 0) h += 4 + gridH
            h += 4 + CHIP_H + PAD
            Card(post, h, title, content, expand, gridH)
        }
        cardsKey = key
        return cards
    }

    // ---- 绘制 ------------------------------------------------------------------------------------

    override fun drawContent(g: CommunityGfx, mx: Int, my: Int) {
        val p = panelBox()
        drawPanel(g, p)
        val titleEnd = drawTitle(g, p, tr(CommunityText.TITLE))
        if (!session.loggedIn) { drawSignedOut(g, p, mx, my); return }
        if (!posts.loaded && !posts.loading && posts.error == null) load(reset = true)
        drawHeader(g, p, titleEnd, mx, my)
        drawTabs(g, p, mx, my)
        g.fill(p.x + 1, p.y + 40, p.right - 1, p.y + 41, 0x18FFFFFF)
        drawList(g, Box(p.x + 6, p.y + 44, p.w - 12, p.h - 50), mx, my)
    }

    private fun drawSignedOut(g: CommunityGfx, p: Box, mx: Int, my: Int) {
        val lines = buildList {
            if (session.expired) add(tr(CommunityText.ERROR_UNAUTHORIZED) to WARN)
            wrap(tr(CommunityText.SIGNED_OUT), p.w - 24).forEach { add(it to SOFT) }
        }
        val loginLabel = tr(CommunityText.LOGIN)
        val bw = max(80, buttonWidth(loginLabel))
        val total = lines.size * LINE + 10 + BUTTON_H
        var y = p.y + max(30, (p.h - total) / 2)
        for ((line, color) in lines) { g.text(line, p.x + (p.w - g.width(line)) / 2, y, color); y += LINE }
        button(g, p.x + (p.w - bw) / 2, y + 10, loginLabel, mx, my, Style.PRIMARY, bw) { openChild(CommunityLoginScreen(this) { user -> onSignedIn(user); null }) }
    }

    private fun drawHeader(g: CommunityGfx, p: Box, titleEnd: Int, mx: Int, my: Int) {
        val y = p.y + 4
        val me = session.me
        val refresh = tr(CommunityText.REFRESH)
        val compose = tr(CommunityText.COMPOSE)
        val canPublish = me?.canPublish == true
        val buttonsW = buttonWidth(refresh) + 4 + if (canPublish) buttonWidth(compose) + 4 else 0
        val nickRoom = (p.right - 6) - (titleEnd + 10) - buttonsW - (4 + 12 + 4 + 6)
        val nick = me?.user?.nickname?.let { ellipsize(it, min(90, max(0, nickRoom))) } ?: ""
        val chipW = 4 + 12 + (if (nick.isNotEmpty()) 4 + g.width(nick) else 0) + 6
        val chip = Box(p.right - 6 - chipW, y, chipW, BUTTON_H)
        accountChip = chip
        val hovered = chip.contains(mx, my) || accountMenu
        g.fill(chip.x, chip.y, chip.right, chip.bottom, if (hovered) 0xFF3A3A3F.toInt() else 0xFF26262B.toInt())
        me?.user?.let { avatar(g, it, chip.x + 4, chip.y + 2, 12) } ?: g.fill(chip.x + 4, chip.y + 2, chip.x + 16, chip.y + 14, PLACEHOLDER)
        if (nick.isNotEmpty()) g.text(nick, chip.x + 20, chip.y + 4, TEXT)
        clickable(chip.x, chip.y, chip.w, chip.h) { accountMenu = true; modal = true }
        var x = chip.x - 4
        x -= buttonWidth(refresh)
        button(g, x, y, refresh, mx, my) { loadMe(); refresh() }
        if (canPublish) {
            x -= 4 + buttonWidth(compose)
            button(g, x, y, compose, mx, my, Style.PRIMARY) { openChild(CommunityComposeScreen(this)) }
        }
    }

    /**
     * 频道页签独占第二行（不与右上角按钮同行）。放不下时先收紧内边距，仍放不下再平分宽度、文字省略，
     * 六个页签始终都在面板内、互不重叠。
     */
    private fun drawTabs(g: CommunityGfx, p: Box, mx: Int, my: Int) {
        val channels = FeedChannel.entries
        val labels = channels.map { tr(it.labelKey) }
        val room = p.w - 16
        val gap = 2
        val pad = listOf(12, 8, 4).firstOrNull { pad -> labels.sumOf { g.width(it) + pad } + gap * (labels.size - 1) <= room }
        val widths = if (pad != null) labels.map { g.width(it) + pad } else List(labels.size) { (room - gap * (labels.size - 1)) / labels.size }
        var x = p.x + 8
        val y = p.y + 24
        channels.forEachIndexed { i, c ->
            val w = widths[i]
            val label = ellipsize(labels[i], w - 2)
            val active = c == channel
            val hovered = mx >= x && my >= y && mx < x + w && my < y + 14
            g.text(label, x + (w - g.width(label) + 1) / 2, y + 3, if (active) TEXT else if (hovered) SOFT else DIM)
            if (active) g.fill(x + 2, y + 13, x + w - 2, y + 15, ACCENT)
            clickable(x, y, w, 15) { if (channel != c) { channel = c; refresh() } }
            x += w + gap
        }
    }

    private fun drawList(g: CommunityGfx, area: Box, mx: Int, my: Int) {
        val cardW = area.w - 6
        val laid = layoutCards(cardW)
        val contentH = laid.sumOf { it.height + CARD_GAP } + FOOTER_H
        val offset = scrollFrame(scroll, area, contentH)
        // 按目标值判断：平滑滚动途中不会重复触发
        if (posts.canLoadMore && scroll.nearEnd(60.0)) load(reset = false)

        g.scissor(area.x, area.y, area.right, area.bottom)
        try {
            var y = area.y - offset
            val now = System.currentTimeMillis()
            for (card in laid) {
                if (y + card.height >= area.y && y <= area.bottom) drawCard(g, card, area.x, y, cardW, area, mx, my, now)
                y += card.height + CARD_GAP
            }
            pageFooter(g, posts, area, area.x, y, cardW, mx, my, tr(channel.emptyKey), tr(CommunityText.NO_MORE)) { load(it) }
        } finally {
            g.endScissor()
        }
        scrollbar(g, area, offset, contentH)
    }

    private fun drawCard(g: CommunityGfx, card: Card, x: Int, y: Int, w: Int, clip: Box, mx: Int, my: Int, now: Long) {
        val post = card.post
        val hovered = mx >= x && my >= y && mx < x + w && my < y + card.height && clip.contains(mx, my)
        g.fill(x, y, x + w, y + card.height, if (hovered) CARD_HOVER else CARD_BG)
        clickable(x, y, w, card.height, clip) { openDetail(post) }
        val inner = w - PAD * 2
        val left = x + PAD
        var cy = y + PAD

        // 作者行：头像、昵称 · 相对时间、置顶
        avatar(g, post.author, left, cy, AVATAR)
        val time = CommunityMc.resolve(CommunityText.relativeTime(post.createdAt, now, ZoneId.systemDefault()))
        val pinned = if (post.pinned) tr(CommunityText.PINNED) else null
        val pinnedW = pinned?.let { g.width(it) + 8 } ?: 0
        val tagW = kindTagWidth(post.kind)
        val nameRoom = inner - AVATAR - 4 - g.width(" · $time") - (if (tagW > 0) tagW + 4 else 0) - pinnedW - 4
        val name = ellipsize(post.author.nickname, max(0, nameRoom))
        g.text(name, left + AVATAR + 4, cy + 4, TEXT)
        g.text(" · $time", left + AVATAR + 4 + g.width(name), cy + 4, DIM)
        kindTag(g, post.kind, left + AVATAR + 4 + g.width(name) + g.width(" · $time") + 4, cy + 2)
        if (pinned != null) {
            val px = x + w - PAD - pinnedW
            g.border(px, cy + 2, px + pinnedW, cy + 14, withAlpha(ACCENT, 0xA0))
            g.text(pinned, px + 4, cy + 4, ACCENT)
        }
        cy += AVATAR + 4

        for (line in card.title) { g.text(line, left, cy, ACCENT); cy += LINE }
        if (card.title.isNotEmpty()) cy += 2
        for (line in card.content) { g.text(line, left, cy, SOFT); cy += LINE }
        if (card.expand) {
            link(g, tr(CommunityText.EXPAND), left, cy + 1, mx, my, clip = clip) { openDetail(post) }
            cy += LINE + 2
        }
        if (card.gridH > 0) {
            cy += 4
            imageGrid(g, post.images, left, cy, inner, clip, mx, my) { i -> openChild(CommunityImageViewer(this, post.images, i)) }
            cy += card.gridH
        }
        cy += 4
        likeRow(g, post, left, cy, clip, mx, my) { toggleLike(post) }
    }

    override fun drawOverlay(g: CommunityGfx, mx: Int, my: Int) {
        val chip = accountChip
        if (accountMenu && chip != null && session.loggedIn) {
            val label = tr(CommunityText.LOGOUT)
            val w = max(chip.w, buttonWidth(label) + 8)
            val x = chip.right - w
            val y = chip.bottom + 2
            g.fill(x, y, x + w, y + BUTTON_H + 8, TOAST_BG)
            g.border(x, y, x + w, y + BUTTON_H + 8, PANEL_EDGE)
            button(g, x + 4, y + 4, label, mx, my, Style.DANGER, w - 8) { accountMenu = false; confirmLogout = true }
        }
        if (confirmLogout) {
            val p = panelBox()
            val yes = tr(CommunityText.LOGOUT_YES)
            val no = tr(CommunityText.LOGOUT_NO)
            val rowW = buttonWidth(yes) + 6 + buttonWidth(no)
            val w = min(p.w - 20, max(rowW + 24, 220))
            val lines = wrap(tr(CommunityText.LOGOUT_CONFIRM), w - 20)
            val h = 12 + lines.size * LINE + 10 + BUTTON_H + 10
            val x = p.x + (p.w - w) / 2
            val y = p.y + (p.h - h) / 2
            g.fill(p.x, p.y, p.right, p.bottom, 0x90000000.toInt())
            g.fill(x, y, x + w, y + h, TOAST_BG)
            g.border(x, y, x + w, y + h, withAlpha(ACCENT, 0x90))
            lines.forEachIndexed { i, line -> g.text(line, x + (w - g.width(line)) / 2, y + 12 + i * LINE, TEXT) }
            val by = y + 12 + lines.size * LINE + 10
            var bx = x + (w - rowW) / 2
            bx += button(g, bx, by, yes, mx, my, Style.DANGER) { logout() } + 6
            button(g, bx, by, no, mx, my) { confirmLogout = false; modal = false }
        }
    }

    override fun onModalDismiss() {
        accountMenu = false
        confirmLogout = false
        modal = false
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (modal || !session.loggedIn) return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
        wheel(scroll, scrollY)
        return true
    }

    private fun openDetail(post: Post) = openChild(CommunityPostScreen(this, post, this))

    companion object {
        private const val PAD = 6
        private const val AVATAR = 16
        private const val CARD_GAP = 6
        private const val MAX_LINES = 6
    }
}
