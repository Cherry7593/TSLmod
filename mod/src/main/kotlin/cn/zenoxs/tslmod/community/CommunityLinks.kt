package cn.zenoxs.tslmod.community

import java.net.URI
import java.net.URISyntaxException

/**
 * 聊天等文本里「打开网址」点击的帖子链接识别：只认 `<baseUrl>/community/<数字 id>`。
 *
 * - 协议、端口必须与 `baseUrl` 完全一致，主机名大小写不敏感，不能带用户信息；
 * - 路径必须恰好是 `baseUrl` 的路径加 `/community/<纯数字>`，可带一个结尾 `/`（位数不设限：超长编号照样接管，
 *   由详情页按「不存在」处理，不会退回原版确认框）；
 * - 查询串与锚点忽略。其余（`/community`、`/community/me`、`/community/topics/…`、`/community/12abc` 等）一律不认，交还原版。
 */
object CommunityLinks {
    private val POST = Regex("^/community/([0-9]+)/?$")

    fun postId(url: String, baseUrl: String): String? = try {
        postId(URI(url), baseUrl)
    } catch (_: URISyntaxException) {
        null
    }

    fun postId(uri: URI, baseUrl: String): String? {
        val base = try { URI(baseUrl.trim().trimEnd('/')) } catch (_: URISyntaxException) { return null }
        if (!uri.isAbsolute || uri.isOpaque || base.scheme == null || base.host == null) return null
        if (!uri.scheme.equals(base.scheme, ignoreCase = true)) return null
        if (uri.host == null || !uri.host.equals(base.host, ignoreCase = true)) return null
        if (uri.port != base.port || uri.rawUserInfo != null) return null
        val basePath = base.rawPath.orEmpty()
        val path = uri.rawPath ?: return null
        if (!path.startsWith(basePath)) return null
        return POST.find(path.substring(basePath.length))?.groupValues?.get(1)
    }
}
