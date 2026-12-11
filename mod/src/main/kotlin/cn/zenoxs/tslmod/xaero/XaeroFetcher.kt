package cn.zenoxs.tslmod.xaero

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

sealed interface FetchResult {
    class Ok(val bytes: ByteArray) : FetchResult
    data object NotFound : FetchResult
    data class Failed(val reason: String) : FetchResult
}

fun interface XaeroFetcher {
    /** 同步 GET；体积超过 [maxBytes]、超时、非 200/404 都返回 [FetchResult.Failed]。 */
    fun get(url: String, maxBytes: Long): FetchResult
}

/** JDK `HttpClient` 实现：单次连接超时 5s（遇瞬时跨境丢包自动轻重试 1 次），响应超时 15s，正文边收边限长。 */
class XaeroHttpFetcher(
    private val userAgent: String,
    private val connectTimeout: Duration = Duration.ofSeconds(5),
    private val readTimeout: Duration = Duration.ofSeconds(15),
    private val maxAttempts: Int = 2,
) : XaeroFetcher {
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(connectTimeout)
        // 静态站不应重定向；不跟随可避免被引到未校验的地址（3xx 按失败处理）。
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    override fun get(url: String, maxBytes: Long): FetchResult {
        val request = try {
            HttpRequest.newBuilder(URI(url)).timeout(readTimeout).header("User-Agent", userAgent).GET().build()
        } catch (e: Exception) {
            return FetchResult.Failed("bad url: ${e.message}")
        }
        var last: FetchResult = FetchResult.Failed("no attempts")
        for (attempt in 1..maxAttempts.coerceAtLeast(1)) {
            val result = getOnce(request, maxBytes)
            if (result !is FetchResult.Failed || result.reason == "interrupted" || result.reason == "unsafe redirect" || result.reason == "body too large") {
                return result
            }
            last = result
        }
        return last
    }

    private fun getOnce(request: HttpRequest, maxBytes: Long): FetchResult {
        val future = client.sendAsync(request) { info ->
            val declared = info.headers().firstValueAsLong("Content-Length").orElse(-1L)
            if (info.statusCode() != 200 || declared > maxBytes) RejectingSubscriber() else LimitedSubscriber(maxBytes)
        }
        return try {
            val response = future.get(connectTimeout.toMillis() + readTimeout.toMillis(), TimeUnit.MILLISECONDS)
            if (!safeFinalUri(response.uri())) return FetchResult.Failed("unsafe redirect")
            when (response.statusCode()) {
                200 -> response.body()?.let { FetchResult.Ok(it) } ?: FetchResult.Failed("body too large")
                404, 410 -> FetchResult.NotFound
                else -> FetchResult.Failed("HTTP ${response.statusCode()}")
            }
        } catch (_: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            FetchResult.Failed("interrupted")
        } catch (_: TimeoutException) {
            future.cancel(true)
            FetchResult.Failed("timeout")
        } catch (e: ExecutionException) {
            FetchResult.Failed(e.cause?.javaClass?.simpleName ?: "error")
        } catch (e: IOException) {
            FetchResult.Failed(e.javaClass.simpleName)
        }
    }

    private fun safeFinalUri(uri: URI): Boolean = when (uri.scheme?.lowercase()) {
        "https" -> true
        "http" -> uri.host?.lowercase() in setOf("127.0.0.1", "localhost")
        else -> false
    }

    /** 不需要正文时立刻取消订阅，而不是把整个正文读完丢弃。 */
    private class RejectingSubscriber : HttpResponse.BodySubscriber<ByteArray?> {
        private val result = CompletableFuture<ByteArray?>()
        override fun getBody(): CompletionStage<ByteArray?> = result
        override fun onSubscribe(s: Flow.Subscription) { s.cancel(); result.complete(null) }
        override fun onNext(items: List<ByteBuffer>) {}
        override fun onError(t: Throwable) { result.complete(null) }
        override fun onComplete() { result.complete(null) }
    }

    /** 超过上限立即取消订阅并以 null 完成，不把大文件读进内存。 */
    private class LimitedSubscriber(private val max: Long) : HttpResponse.BodySubscriber<ByteArray?> {
        private val result = CompletableFuture<ByteArray?>()
        private val out = ByteArrayOutputStream()
        private var subscription: Flow.Subscription? = null

        override fun getBody(): CompletionStage<ByteArray?> = result
        override fun onSubscribe(s: Flow.Subscription) { subscription = s; s.request(Long.MAX_VALUE) }
        override fun onNext(items: List<ByteBuffer>) {
            if (result.isDone) return
            for (buffer in items) {
                if (out.size().toLong() + buffer.remaining() > max) {
                    subscription?.cancel()
                    result.complete(null)
                    return
                }
                val chunk = ByteArray(buffer.remaining())
                buffer.get(chunk)
                out.write(chunk)
            }
        }
        override fun onError(t: Throwable) { result.completeExceptionally(t) }
        override fun onComplete() { result.complete(out.toByteArray()) }
    }
}
