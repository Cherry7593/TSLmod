package cn.zenoxs.tslmod.community

import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * 登录状态：令牌（内存 + [TokenStore] 文件）与当前账号资料，可在任意线程读取。
 *
 * - 内存状态的变更都在同一把锁里完成，令牌文件的写入 / 删除按同样顺序排进串行的 [io] 线程，
 *   主线程不碰磁盘，也不会出现「先删后写」的乱序。
 * - 401 由 HTTP 线程回调 [onUnauthorized]，只清掉触发它的那个令牌：重新登录后旧请求迟到的 401 不会误伤新令牌。
 * - [logout] 的清理挂在接口请求本身上，调用方取消返回的 future 也不会跳过删除本地令牌。
 */
class CommunitySession(
    private val store: TokenStore,
    private val log: CommunityLog = CommunityLog.Slf4j,
    private val io: Executor = DEFAULT_IO,
) {
    private val lock = Any()

    @Volatile
    var token: Secret? = store.read()
        private set

    @Volatile
    var me: Me? = null

    /** 上一次因为 401 掉线，界面据此提示「登录已失效，请重新登录。」；重新登录或主动退出后清除。 */
    @Volatile
    var expired = false
        private set

    val loggedIn get() = token != null

    fun signIn(token: Secret, user: Author) {
        synchronized(lock) {
            this.token = token
            me = Me(user, canPublish = me?.takeIf { it.user.id == user.id }?.canPublish ?: false)
            expired = false
            // 写不进去时只在内存里保留：本次游戏内可用，重启后需要重新登录
            persist("保存") { store.write(token) }
        }
    }

    fun onUnauthorized(used: Secret) {
        synchronized(lock) {
            if (token != used) return
            clear()
            expired = true
        }
    }

    /** 退出登录：先调 `/auth/logout`，无论成败都删掉本地令牌。返回的 future 在本地令牌删除后完成。 */
    fun logout(api: CommunityApi): CompletableFuture<Unit> {
        val done = CompletableFuture<Unit>()
        val used = token
        if (used == null) {
            synchronized(lock) { clear(); expired = false }
            io.execute { done.complete(Unit) }
            return done
        }
        api.logout().whenComplete { _, _ ->
            synchronized(lock) {
                // 令牌本来就失效时 logout 会 401（已被清掉）：这是主动退出，不提示「登录已失效」
                if (token == used || token == null) { clear(); expired = false }
            }
            io.execute { done.complete(Unit) }
        }
        return done
    }

    /** 等待已排队的令牌文件操作完成（测试用）。 */
    fun flush() = CompletableFuture.runAsync({}, io).join()

    /** 必须在 [lock] 内调用。 */
    private fun clear() {
        token = null
        me = null
        persist("删除") { store.delete() }
    }

    private fun persist(action: String, op: () -> Unit) = io.execute {
        try {
            op()
        } catch (e: IOException) {
            log.warn("无法${action}本地社区令牌：${e.javaClass.simpleName}")
        } catch (e: RuntimeException) {
            log.warn("无法${action}本地社区令牌：${e.javaClass.simpleName}")
        }
    }

    companion object {
        private val DEFAULT_IO: Executor by lazy {
            Executors.newSingleThreadExecutor { r -> Thread(r, "TSLmod-community-token").apply { isDaemon = true } }
        }
    }
}
