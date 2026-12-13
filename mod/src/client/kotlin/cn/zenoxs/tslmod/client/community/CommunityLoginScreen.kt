package cn.zenoxs.tslmod.client.community

import cn.zenoxs.tslmod.community.Author
import cn.zenoxs.tslmod.community.CommunityText
import cn.zenoxs.tslmod.community.DeviceLogin
import kotlin.math.max
import net.minecraft.client.gui.screens.Screen

/**
 * 设备码登录：大字显示验证码，可打开浏览器或复制网址；每 tick 按状态机的节奏轮询，
 * 关闭界面即停止轮询（作用域取消在途请求，状态机作废迟到结果）。
 */
/**
 * [onSignedIn] 在登录成功后调用：返回下一个界面则替换登录页（例如点聊天链接时直接进帖子），
 * 返回 null 则回到父界面。取消登录回到父界面。
 */
internal class CommunityLoginScreen(
    parent: Screen?,
    private val onSignedIn: (Author) -> CommunityScreen?,
) : CommunityScreen(parent) {
    private val api get() = CommunityClient.api
    private val login = DeviceLogin()
    private var started = false
    private var copiedUntil = 0L

    override fun init() {
        super.init()
        if (started) return
        started = true
        start()
    }

    private fun start() {
        val gen = login.begin() ?: return
        call(api.requestDeviceCode(CommunityClient.clientName)) { login.onDeviceCode(gen, it) }
    }

    override fun tick() {
        val code = login.pollDue() ?: return
        val gen = login.generation
        call(api.pollToken(code)) { result ->
            login.onPoll(gen, result)
            val success = login.state as? DeviceLogin.State.Success ?: return@call
            CommunityClient.session.signIn(success.token, success.user)
            login.cancel()
            onSignedIn(success.user)?.let(::replaceWith) ?: back()
        }
    }

    override fun onDispose() = login.cancel()

    override fun panelBox(): Box {
        val w = minOf(width - 12, 320)
        return panel(320, contentHeight(w - 24))
    }

    private fun codeScale(w: Int) = if (w >= 240) 3 else 2

    private fun hintLines(w: Int) = wrap(tr(CommunityText.LOGIN_HINT), w)

    private fun contentHeight(inner: Int) = 26 + hintLines(inner).size * LINE + 8 + LINE + 8 * codeScale(inner + 24) + 6 + LINE + 8 + LINE + 10 + BUTTON_H + 10

    override fun drawContent(g: CommunityGfx, mx: Int, my: Int) {
        val p = panelBox()
        drawPanel(g, p)
        drawTitle(g, p, tr(CommunityText.LOGIN_TITLE))
        val inner = p.w - 24
        val cx = p.x + p.w / 2
        var y = p.y + 26
        for (line in hintLines(inner)) { g.text(line, p.x + 12, y, SOFT); y += LINE }
        y += 8
        val label = tr(CommunityText.LOGIN_CODE)
        g.text(label, cx - g.width(label) / 2, y, DIM)
        y += LINE + 2

        val waiting = login.state as? DeviceLogin.State.Waiting
        val code = waiting?.userCode ?: "----"
        val scale = codeScale(p.w)
        g.scaled(cx - g.width(code) * scale / 2f, y.toFloat(), scale.toFloat()) { g.text(code, 0, 0, if (waiting != null) ACCENT else MUTED) }
        y += 8 * scale + 4
        val url = waiting?.verifyUrl
        if (url != null) {
            val shown = ellipsize(url, inner)
            g.text(shown, cx - g.width(shown) / 2, y, LINK)
        }
        y += LINE + 8

        val (status, color) = statusText()
        val shownStatus = ellipsize(status, inner)
        g.text(shownStatus, cx - g.width(shownStatus) / 2, y, color)
        y += LINE + 10

        val buttons = buildList<Pair<String, () -> Unit>> {
            if (waiting != null) {
                val open: () -> Unit = { CommunityMc.openUri(waiting.verifyUrl) }
                val copy: () -> Unit = { CommunityMc.copy(waiting.verifyUrl); copiedUntil = System.currentTimeMillis() + 2500 }
                add(tr(CommunityText.LOGIN_OPEN_BROWSER) to open)
                add(tr(CommunityText.LOGIN_COPY_URL) to copy)
            } else if (!login.active) {
                add(tr(CommunityText.LOGIN_RETRY) to { start() })
            }
            add(tr(CommunityText.CANCEL) to { back() })
        }
        val widths = buttons.map { buttonWidth(it.first) }
        val total = widths.sum() + 6 * (buttons.size - 1)
        var bx = p.x + max(6, (p.w - total) / 2)
        buttons.forEachIndexed { i, (text, action) ->
            val style = if (i == 0 && buttons.size > 1) Style.PRIMARY else Style.NORMAL
            button(g, bx, y, text, mx, my, style, minOf(widths[i], p.right - 6 - bx), action = action)
            bx += widths[i] + 6
        }
    }

    private fun statusText(): Pair<String, Int> = when (val state = login.state) {
        DeviceLogin.State.Idle, DeviceLogin.State.Requesting -> tr(CommunityText.LOADING) to DIM
        is DeviceLogin.State.Waiting ->
            if (System.currentTimeMillis() < copiedUntil) tr(CommunityText.LOGIN_COPIED) to OK else tr(CommunityText.LOGIN_WAITING) to DIM
        is DeviceLogin.State.Success -> tr(CommunityText.LOGIN_SUCCESS, state.user.nickname) to OK
        DeviceLogin.State.Denied -> tr(CommunityText.LOGIN_DENIED) to WARN
        DeviceLogin.State.Expired -> tr(CommunityText.LOGIN_EXPIRED) to WARN
        is DeviceLogin.State.Failed -> CommunityMc.resolve(CommunityText.error(state.error)) to WARN
    }
}
