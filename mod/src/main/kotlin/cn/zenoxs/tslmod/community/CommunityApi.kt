package cn.zenoxs.tslmod.community

import com.google.gson.JsonObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.Flow
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.slf4j.LoggerFactory

/** 社区请求日志出口：只记方法、路径（不含查询串）与状态，绝不带令牌、设备码或请求体。 */
interface CommunityLog {
    fun info(message: String)
    fun warn(message: String)

    object Slf4j : CommunityLog {
        private val logger = LoggerFactory.getLogger("tslmod/community")
        override fun info(message: String) = logger.debug(message)
        override fun warn(message: String) = logger.warn(message)
    }
}

/**
 * `/api/mod/v1` 客户端：JDK `HttpClient` 全异步，回调在后台线程上完成，由调用方切回主线程。
 *
 * - 带 Bearer 的请求一收到 401 响应头就回调 [onUnauthorized]（附上这次用的令牌，调用方据此只清掉同一个令牌），且不再重发。
 * - 发评论 / 发帖带 requestId，网络失败（超时、连接中断）时用完全相同的请求体自动重发一次。
 * - 返回的 future 被取消时会中止底层 HTTP 交换。
 * - 不跟随重定向，避免令牌被带到别处；响应体有大小上限；固定 HTTP/1.1。
 */
class CommunityApi(
    baseUrl: String,
    private val userAgent: String,
    private val credentials: () -> Secret?,
    private val onUnauthorized: (Secret) -> Unit,
    private val log: CommunityLog = CommunityLog.Slf4j,
    private val timeouts: Timeouts = Timeouts(),
    executor: Executor = DEFAULT_EXECUTOR,
) {
    data class Timeouts(
        val connect: Duration = Duration.ofSeconds(10),
        val request: Duration = Duration.ofSeconds(20),
        val upload: Duration = Duration.ofSeconds(180),
        val image: Duration = Duration.ofSeconds(30),
    )

    val baseUrl = baseUrl.trimEnd('/')
    private val api = this.baseUrl + PREFIX
    // 固定 HTTP/1.1：明文 http（本地预览）下 JDK 默认会发 h2c 升级请求，Node 服务端直接断开连接
    private val http: HttpClient = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(timeouts.connect)
        .followRedirects(HttpClient.Redirect.NEVER)
        .executor(executor)
        .build()

    // ---- 设备码登录（匿名） ---------------------------------------------------------------------

    fun requestDeviceCode(clientName: String) =
        postJson("/auth/device", JsonObject().apply { addProperty("clientName", clientName) }, auth = false, parse = CommunityJson::deviceCode)

    fun pollToken(deviceCode: Secret) =
        postJson("/auth/token", JsonObject().apply { addProperty("deviceCode", deviceCode.value) }, auth = false, parse = CommunityJson::tokenPoll)

    /** 显式指定要吊销的令牌，不读当前凭据：退出与并发重新登录交错时不会吊销到新令牌。 */
    fun logout(token: Secret): CompletableFuture<ApiResult<Unit>> =
        send("POST", "/auth/logout", HttpRequest.BodyPublishers.noBody(), null, auth = true, retries = 0, timeouts.request, token) { }

    // ---- 社区（Bearer） -------------------------------------------------------------------------

    fun me() = get("/me", CommunityJson::me)

    fun feed(channel: FeedChannel, cursor: String?, limit: Int = 20) =
        get("/feed" + query("limit" to limit.toString(), "cursor" to cursor, "kind" to channel.kind), CommunityJson::feed)

    fun post(id: String) = withId(id) { get("/posts/$it", CommunityJson::postDetail) }

    fun comments(postId: String, cursor: String?, limit: Int = 20) = withId(postId) {
        get("/posts/$it/comments" + query("limit" to limit.toString(), "cursor" to cursor), CommunityJson::comments)
    }

    fun like(postId: String, liked: Boolean) = withId(postId) {
        postJson("/posts/$it/like", JsonObject().apply { addProperty("liked", liked) }, auth = true, parse = CommunityJson::like)
    }

    fun comment(postId: String, content: String, replyToId: String?, requestId: String) = withId(postId) {
        val body = JsonObject().apply {
            addProperty("content", content)
            if (replyToId != null) addProperty("replyToId", replyToId)
            addProperty("requestId", requestId)
        }
        postJson("/posts/$it/comments", body, auth = true, retries = 1, parse = CommunityJson::commentCreated)
    }

    fun publish(content: String, images: List<PickedImage>, requestId: String): CompletableFuture<ApiResult<PublishResult>> {
        val body = CommunityImages.publishBody(content, images, requestId)
        val publisher = try {
            HttpRequest.BodyPublishers.concat(*body.segments.map { segment ->
                when (segment) {
                    is MultipartBody.Segment.Bytes -> HttpRequest.BodyPublishers.ofByteArray(segment.bytes)
                    is MultipartBody.Segment.File -> HttpRequest.BodyPublishers.ofFile(segment.path)
                }
            }.toTypedArray())
        } catch (_: IOException) {
            return CompletableFuture.completedFuture(ApiResult.Failure(0, "local_file", null))
        }
        return send("POST", "/posts", publisher, body.contentType, auth = true, retries = 1, timeouts.upload, parse = CommunityJson::published)
    }

    /** 图片代理（匿名）：只取 http(s) 地址，成功时返回 PNG 原始字节。 */
    fun image(url: String): CompletableFuture<ApiResult<ByteArray>> {
        val uri = try {
            URI(url).takeIf { it.scheme == "https" || it.scheme == "http" } ?: throw IllegalArgumentException()
        } catch (_: Exception) {
            return CompletableFuture.completedFuture(ApiResult.Failure(0, "bad_url", null))
        }
        val request = HttpRequest.newBuilder(uri).timeout(timeouts.image).header("User-Agent", userAgent).header("Accept", "image/png").GET().build()
        return exchange(request, "GET", uri.path, null, retries = 0, maxBytes = MAX_IMAGE_BYTES, timeouts.image) { status, bytes ->
            if (status == 200) ApiResult.Ok(bytes) else CommunityJson.envelope(status, bytes.toString(Charsets.UTF_8)) { bytes }
        }
    }

    // ---- 内部 ---------------------------------------------------------------------------------

    private fun <T> get(path: String, parse: (JsonObject) -> T) =
        send("GET", path, null, null, auth = true, retries = 0, timeouts.request, parse = parse)

    private fun <T> postJson(path: String, body: JsonObject, auth: Boolean, retries: Int = 0, parse: (JsonObject) -> T) =
        send("POST", path, HttpRequest.BodyPublishers.ofString(body.toString(), Charsets.UTF_8), "application/json", auth, retries, timeouts.request, parse = parse)

    private fun <T> send(
        method: String,
        path: String,
        body: HttpRequest.BodyPublisher?,
        contentType: String?,
        auth: Boolean,
        retries: Int,
        timeout: Duration,
        explicitToken: Secret? = null,
        parse: (JsonObject) -> T,
    ): CompletableFuture<ApiResult<T>> {
        val token = if (auth) explicitToken ?: credentials() ?: return CompletableFuture.completedFuture(ApiResult.Failure(401, "unauthorized", null)) else null
        val builder = HttpRequest.newBuilder(URI.create(api + path))
            .timeout(timeout)
            .header("User-Agent", userAgent)
            .header("Accept", "application/json")
        if (token != null) builder.header("Authorization", "Bearer ${token.value}")
        if (contentType != null) builder.header("Content-Type", contentType)
        builder.method(method, body ?: HttpRequest.BodyPublishers.noBody())
        return exchange(builder.build(), method, path.substringBefore('?'), token, retries, MAX_JSON_BYTES, timeout) { status, bytes ->
            CommunityJson.envelope(status, bytes.toString(Charsets.UTF_8), parse)
        }
    }

    private fun <T> exchange(
        request: HttpRequest,
        method: String,
        logPath: String,
        token: Secret?,
        retries: Int,
        maxBytes: Long,
        timeout: Duration,
        decode: (Int, ByteArray) -> ApiResult<T>,
    ): CompletableFuture<ApiResult<T>> {
        val result = CompletableFuture<ApiResult<T>>()
        val inFlight = AtomicReference<CompletableFuture<*>>()
        fun attempt(left: Int) {
            // 收到响应头就处理 401：即使随后正文读取失败，也立即丢弃令牌且不再重发
            val status = AtomicInteger()
            val future = http.sendAsync(request) { info ->
                status.set(info.statusCode())
                if (info.statusCode() == 401 && token != null) onUnauthorized(token)
                LimitedBody(maxBytes)
            }
            inFlight.set(future)
            if (result.isDone) { future.cancel(true); return }
            // JDK 的 request timeout 只管到响应头；正文卡住时由这里按同一时限中止整次交换
            val timedOut = AtomicBoolean(false)
            val timer = TIMER.schedule({
                if (!future.isDone) { timedOut.set(true); future.cancel(true) }
            }, timeout.toMillis(), TimeUnit.MILLISECONDS)
            future.whenComplete { response, error ->
                timer.cancel(false) // 交换已结束：撤销计时，不再持有响应
                if (result.isDone) return@whenComplete
                if (error != null) {
                    val cause = unwrap(error)
                    if (cause is CancellationException && !timedOut.get()) { result.cancel(true); return@whenComplete }
                    val isTimeout = timedOut.get() || cause is HttpTimeoutException
                    val reason = if (timedOut.get()) "HttpTimeoutException" else cause.javaClass.simpleName
                    log.warn("$method $logPath 失败：$reason")
                    if (status.get() == 401) { result.complete(ApiResult.Failure(401, "unauthorized", null)); return@whenComplete }
                    if (left > 0) { attempt(left - 1); return@whenComplete }
                    result.complete(ApiResult.NetworkError(timeout = isTimeout, reason = reason))
                    return@whenComplete
                }
                val status = response.statusCode()
                log.info("$method $logPath -> $status")
                result.complete(
                    try {
                        decode(status, response.body())
                    } catch (_: RuntimeException) {
                        ApiResult.Failure(status, "bad_response", null)
                    },
                )
            }
        }
        result.whenComplete { _, _ -> if (result.isCancelled) inFlight.get()?.cancel(true) }
        attempt(retries)
        return result
    }

    private fun <T> withId(id: String, call: (String) -> CompletableFuture<ApiResult<T>>): CompletableFuture<ApiResult<T>> =
        if (ID.matches(id)) call(id) else CompletableFuture.completedFuture(ApiResult.Failure(404, "not_found", null))

    private fun query(vararg params: Pair<String, String?>): String {
        val parts = params.filter { it.second != null }.map { (k, v) -> "$k=" + URLEncoder.encode(v, Charsets.UTF_8) }
        return if (parts.isEmpty()) "" else "?" + parts.joinToString("&")
    }

    /** 响应体收集器：超过 [max] 字节立即中止。 */
    private class LimitedBody(private val max: Long) : HttpResponse.BodySubscriber<ByteArray> {
        private val out = ByteArrayOutputStream()
        private val body = CompletableFuture<ByteArray>()
        private var subscription: Flow.Subscription? = null
        private var size = 0L

        override fun getBody() = body

        override fun onSubscribe(subscription: Flow.Subscription) {
            this.subscription = subscription
            subscription.request(Long.MAX_VALUE)
        }

        override fun onNext(items: List<ByteBuffer>) {
            if (body.isDone) return
            for (buffer in items) {
                size += buffer.remaining()
                if (size > max) {
                    subscription?.cancel()
                    body.completeExceptionally(IOException("响应体超过上限"))
                    return
                }
                val chunk = ByteArray(buffer.remaining())
                buffer.get(chunk)
                out.write(chunk)
            }
        }

        override fun onError(throwable: Throwable) {
            body.completeExceptionally(throwable)
        }

        override fun onComplete() {
            body.complete(out.toByteArray())
        }
    }

    companion object {
        const val PREFIX = "/api/mod/v1"
        private const val MAX_JSON_BYTES = 4L * 1024 * 1024
        private const val MAX_IMAGE_BYTES = 16L * 1024 * 1024
        private val ID = Regex("^[0-9]{1,20}$")

        /** 整次交换的截止计时；撤销的任务立即移出队列。 */
        private val TIMER: ScheduledThreadPoolExecutor by lazy {
            ScheduledThreadPoolExecutor(1) { r -> Thread(r, "TSLmod-community-timeout").apply { isDaemon = true } }
                .apply { removeOnCancelPolicy = true }
        }

        private val DEFAULT_EXECUTOR: Executor by lazy {
            val counter = AtomicInteger()
            Executors.newCachedThreadPool { runnable ->
                Thread(runnable, "TSLmod-community-http-${counter.incrementAndGet()}").apply { isDaemon = true }
            }
        }

        private fun unwrap(error: Throwable): Throwable {
            var e = error
            while ((e is CompletionException || e is java.util.concurrent.ExecutionException) && e.cause != null) e = e.cause!!
            return e
        }

        /** User-Agent：`TSLmod/<版本> (Minecraft <版本>)`。 */
        fun userAgent(modVersion: String, mcVersion: String) = "TSLmod/$modVersion (Minecraft $mcVersion)"

        /** 设备名：「TSLmod 版本 · Fabric MC 版本」，不带电脑名。 */
        fun clientName(modVersion: String, mcVersion: String) = "TSLmod $modVersion · Fabric $mcVersion"
    }
}
