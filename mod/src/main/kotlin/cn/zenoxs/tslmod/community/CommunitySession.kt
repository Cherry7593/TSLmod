package cn.zenoxs.tslmod.community

import java.io.IOException
import java.util.concurrent.CompletableFuture

/**
 * 登录状态：令牌（内存 + [TokenStore] 文件）与当前账号资料。可在任意线程读取；
 * 401 由 HTTP 线程回调 [onUnauthorized]，只清掉触发它的那个令牌（重新登录后旧请求的迟到 401 不会误伤新令牌）。
 */
class CommunitySession(
    private val store: TokenStore,
    private val log: CommunityLog = CommunityLog.Slf4j,
) {
    @Volatile
    var token: Secret? = store.read()
        private set

    @Volatile
    var me: Me? = null

    /** 上一次因为 401 掉线，界面据此提示「登录已失效，请重新登录。」；重新登录后清除。 */
    @Volatile
    var expired = false

    val loggedIn get() = token != null

    fun signIn(token: Secret, user: Author) {
        this.token = token
        me = Me(user, canPublish = me?.takeIf { it.user.id == user.id }?.canPublish ?: false)
        expired = false
        try {
            store.write(token)
        } catch (e: IOException) {
            // 只在内存里保留：本次游戏内可用，重启后需要重新登录
            log.warn("无法保存社区登录状态：${e.javaClass.simpleName}")
        }
    }

    fun onUnauthorized(used: Secret) {
        synchronized(this) {
            if (token != used) return
            clearLocal()
        }
        expired = true
    }

    /** 退出登录：先调 `/auth/logout`，无论成败都删掉本地令牌。 */
    fun logout(api: CommunityApi): CompletableFuture<Unit> {
        if (token == null) { clearLocal(); expired = false; return CompletableFuture.completedFuture(Unit) }
        // 令牌本来就失效时 logout 会 401：这是主动退出，不提示「登录已失效」
        return api.logout().handle { _, _ -> clearLocal(); expired = false }
    }

    fun clearLocal() {
        synchronized(this) {
            token = null
            me = null
        }
        try {
            store.delete()
        } catch (e: IOException) {
            log.warn("无法删除本地社区令牌：${e.javaClass.simpleName}")
        }
    }
}
