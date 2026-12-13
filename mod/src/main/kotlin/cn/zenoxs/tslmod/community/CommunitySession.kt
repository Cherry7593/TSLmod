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

    /** 会话代次：每次登录或清除令牌加一。迟到的请求结果据此判断还属不属于当前登录。 */
    @Volatile
    var generation = 0L
        private set

    /** 「登录已失效」事件计数：只有真正因 401 清掉当前令牌时加一，界面对同一事件只处理一次。 */
    @Volatile
    var expiryCount = 0L
        private set

    private var lastCleared: Secret? = null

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
            generation++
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
            expiryCount++
        }
    }

    /** 只在发起请求时的会话代次仍是当前代次时写回账号资料（旧账号的迟到 `/me` 不覆盖新账号）。 */
    fun updateMe(fromGeneration: Long, value: Me) {
        synchronized(lock) { if (generation == fromGeneration && token != null) me = value }
    }

    /**
     * 退出登录：先用当时的令牌调 `/auth/logout`，无论成败都删掉本地令牌。
     * 令牌与代次在锁内一次取定，期间若已重新登录（代次变了），不碰新的会话。
     * 返回的 future 在本地删除执行后完成，值表示退出的那份令牌是否确实已不在本地（删除失败为 false）。
     */
    fun logout(api: CommunityApi): CompletableFuture<Boolean> {
        val done = CompletableFuture<Boolean>()
        val (used, gen) = synchronized(lock) { token to generation }
        if (used == null) {
            synchronized(lock) { if (generation == gen) { clear(); expired = false } }
            io.execute { done.complete(!store.exists()) }
            return done
        }
        api.logout(used).whenComplete { _, _ ->
            // 期间已换号登录时，文件里是新令牌，旧令牌自然不在了；否则核对文件确实删掉
            val superseded = synchronized(lock) {
                when {
                    generation == gen -> { clear(); expired = false }
                    // 令牌本来就失效时 logout 会 401 并已清掉：这是主动退出，不提示「登录已失效」
                    token == null && lastCleared == used -> expired = false
                }
                token != null
            }
            io.execute { done.complete(superseded || !store.exists()) }
        }
        return done
    }

    /** 等待已排队的令牌文件操作完成（测试用）。 */
    fun flush() = CompletableFuture.runAsync({}, io).join()

    /** 必须在 [lock] 内调用。 */
    private fun clear() {
        lastCleared = token
        token = null
        generation++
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
