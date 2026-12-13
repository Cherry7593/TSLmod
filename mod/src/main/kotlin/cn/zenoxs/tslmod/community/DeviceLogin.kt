package cn.zenoxs.tslmod.community

/**
 * 设备码登录状态机（契约第 2 节）。只管「什么时候该做什么」，不发请求：
 * 界面每 tick 调 [pollDue]，拿到设备码就发一次轮询，结果回到主线程后交给 [onPoll]。
 *
 * - 每次 [begin] 开一代 [generation]；取消或重新获取后，旧一代的迟到结果一律丢弃。
 * - 同一时刻最多一个轮询在途；按 `interval` 秒节奏轮询，`slow_down` 时在服务端间隔基础上再放慢 [SLOW_DOWN_STEP_MS]。
 * - 本地按 `expiresIn` 计时，到期即停止轮询并进入 [State.Expired]，不再发请求；
 *   在途请求到期后才返回的 `ok` 仍以服务端为准（令牌已签发，丢掉反而占用账号的令牌名额）。
 * - 设备码只留在本对象私有字段里，状态对象不含设备码与令牌之外的敏感信息（令牌由 [Secret] 打码）。
 */
class DeviceLogin(private val clock: () -> Long = System::currentTimeMillis) {
    sealed interface State {
        data object Idle : State
        data object Requesting : State
        data class Waiting(val userCode: String, val verifyUrl: String, val expiresAtMs: Long, val intervalMs: Long, val nextPollAtMs: Long) : State
        data class Success(val token: Secret, val user: Author) : State
        data object Denied : State
        data object Expired : State
        /** 申请设备码失败（连不上、限频、服务不可用等），可以重新获取。 */
        data class Failed(val error: ApiResult<Nothing>) : State
    }

    var state: State = State.Idle
        private set
    var generation = 0
        private set
    private var deviceCode: Secret? = null
    private var polling = false

    val active get() = state is State.Requesting || state is State.Waiting

    /** 开始（或重新获取）：返回本代编号；已在进行中时返回 null。 */
    fun begin(): Int? {
        if (active) return null
        generation++
        deviceCode = null
        polling = false
        state = State.Requesting
        return generation
    }

    fun onDeviceCode(gen: Int, result: ApiResult<DeviceCode>) {
        if (gen != generation || state != State.Requesting) return
        state = when (result) {
            is ApiResult.Ok -> {
                val code = result.data
                val now = clock()
                val interval = seconds(code.interval)
                deviceCode = code.deviceCode
                State.Waiting(code.userCode, code.verifyUrl, now + code.expiresIn.coerceAtLeast(1) * 1000L, interval, now + interval)
            }
            is ApiResult.Failure -> State.Failed(result)
            is ApiResult.NetworkError -> State.Failed(result)
        }
    }

    /** 到点且没有轮询在途时返回要轮询的设备码（并记为在途）；已过期则转入 [State.Expired]。 */
    fun pollDue(): Secret? {
        val waiting = state as? State.Waiting ?: return null
        val now = clock()
        if (now >= waiting.expiresAtMs) { expire(); return null }
        if (polling || now < waiting.nextPollAtMs) return null
        polling = true
        return deviceCode
    }

    fun onPoll(gen: Int, result: ApiResult<TokenPoll>) {
        if (gen != generation) return
        val waiting = state as? State.Waiting ?: return
        polling = false
        val now = clock()
        val next: State = when (result) {
            is ApiResult.Ok -> when (val poll = result.data) {
                // 放慢过就不再提速（同 RFC 8628），只会跟随服务端变得更慢
                is TokenPoll.Pending -> waiting.retryAfter(now, maxOf(waiting.intervalMs, seconds(poll.interval)))
                is TokenPoll.SlowDown -> waiting.retryAfter(now, slower(waiting.intervalMs, poll.interval))
                is TokenPoll.Ok -> State.Success(poll.token, poll.user)
                TokenPoll.Denied -> State.Denied
                TokenPoll.Expired -> State.Expired
            }
            // 限频按放慢处理；网络抖动与 5xx 原节奏重试（直到本地过期）；其他 4xx 说明这次登录走不下去了
            is ApiResult.Failure -> when {
                result.rateLimited -> waiting.retryAfter(now, slower(waiting.intervalMs, 0))
                result.status >= 500 || result.code == "bad_response" -> waiting.retryAfter(now, waiting.intervalMs)
                else -> State.Failed(result)
            }
            is ApiResult.NetworkError -> waiting.retryAfter(now, waiting.intervalMs)
        }
        if (next is State.Waiting && now >= next.expiresAtMs) { expire(); return }
        if (next !is State.Waiting) deviceCode = null
        state = next
    }

    /** 玩家取消或关闭界面：停止轮询，迟到结果作废。 */
    fun cancel() {
        generation++
        deviceCode = null
        polling = false
        state = State.Idle
    }

    private fun expire() {
        deviceCode = null
        polling = false
        state = State.Expired
    }

    private fun State.Waiting.retryAfter(now: Long, intervalMs: Long) = copy(intervalMs = intervalMs, nextPollAtMs = now + intervalMs)

    companion object {
        const val SLOW_DOWN_STEP_MS = 5_000L
        private const val MIN_INTERVAL_MS = 1_000L
        /** 自己放慢时的上限；服务端要求的间隔再长也照办（只防离谱值）。 */
        private const val MAX_SLOW_MS = 60_000L
        private const val MAX_SERVER_MS = 600_000L

        private fun seconds(interval: Int) = (interval * 1000L).coerceIn(MIN_INTERVAL_MS, MAX_SERVER_MS)

        private fun slower(currentMs: Long, serverInterval: Int): Long {
            val base = maxOf(currentMs, seconds(serverInterval))
            return maxOf(base, (base + SLOW_DOWN_STEP_MS).coerceAtMost(MAX_SLOW_MS))
        }
    }
}
