package cn.zenoxs.tslmod.client.community

import cn.zenoxs.tslmod.client.TslModClient
import cn.zenoxs.tslmod.community.CommunityLinks
import java.net.URI
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen

/**
 * 文本里「打开网址」点到社区帖子链接时，改为在游戏里打开帖子详情（由 `ScreenClickUrlMixin` 在原版
 * `Screen.clickUrlAction` 开头调用）。四个版本里聊天栏 / 聊天界面、书本、死亡界面与服务端对话框的打开网址都汇聚到这个方法。
 *
 * 只做本地判断并切换界面，不联网；不认的链接、关掉开关或原版「网页链接」选项关闭时，原样交还原版流程。
 */
object CommunityLinkOpener {
    /** 被注入的原版方法（四版同名同签名）；`CommunityLinkOpenerTest` 在各版本的类路径上校验它确实存在。 */
    const val CLICK_URL_ACTION = "clickUrlAction(Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/gui/screens/Screen;Ljava/net/URI;)Z"

    /** 我们自己要走原版流程（「用浏览器打开」）时临时放行，避免再被拦回来。只在渲染线程上读写。 */
    private var bypass = false

    /** 返回 true 表示已接管（原版不再弹确认框或打开浏览器）。 */
    @JvmStatic
    fun tryOpen(minecraft: Minecraft, screen: Screen?, uri: URI): Boolean {
        if (bypass || !TslModClient.config.community.openLinksInGame) return false
        // 玩家在原版设置里关了「网页链接」时原版什么也不做，这里也不越权打开
        if (!minecraft.options.chatLinks().get()) return false
        val id = CommunityLinks.postId(uri, CommunityClient.baseUrl) ?: return false
        val url = uri.toString()
        val detail = { CommunityPostScreen.standalone(screen, id, url) }
        CommunityMc.setScreen(if (CommunityClient.session.loggedIn) detail() else CommunityLoginScreen(screen) { detail() })
        return true
    }

    /** 走原版打开网址流程（确认框 / 系统浏览器），本次不拦截。 */
    internal fun <T> passThrough(action: () -> T): T {
        val previous = bypass
        bypass = true
        try {
            return action()
        } finally {
            bypass = previous
        }
    }
}
