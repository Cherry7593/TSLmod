package cn.zenoxs.tslmod.community

import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Collections
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * 用 JDK 自带的 HTTP 服务假扮官网，走完设备码 → pending → ok → me → feed → like → comment → 发动态（multipart），
 * 并核对鉴权头、请求体与日志里都不泄露令牌和设备码。
 */
class CommunityEndToEndTest {
    @TempDir
    lateinit var dir: Path

    private class Recorded(val method: String, val path: String, val query: String?, val authorization: String?, val userAgent: String?,
                           val contentType: String?, val body: ByteArray)

    private class Reply(val status: Int, val body: ByteArray, val contentType: String = "application/json", val delayMs: Long = 0, val contentLength: Long? = null)

    private val deviceCode = "RbmDdQjtfs62E9GC0WsgLkMJ5OeywNYSNGcelsnEJEg"
    private val token = "tslmod_" + "Zq9" + "x".repeat(40)
    private val requests = Collections.synchronizedList(ArrayList<Recorded>())
    private val routes = HashMap<String, (Recorded) -> Reply>()
    private val logs = Collections.synchronizedList(ArrayList<String>())
    private val log = object : CommunityLog {
        override fun info(message: String) { logs += message }
        override fun warn(message: String) { logs += message }
    }
    private lateinit var server: HttpServer
    private lateinit var base: String
    private val pool = Executors.newCachedThreadPool()
    private val direct = java.util.concurrent.Executor { it.run() }

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = pool
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
        base = "http://127.0.0.1:${server.address.port}"
    }

    @AfterEach
    fun stop() {
        server.stop(0)
        pool.shutdownNow()
    }

    private fun handle(exchange: HttpExchange) {
        val recorded = Recorded(
            exchange.requestMethod, exchange.requestURI.path, exchange.requestURI.rawQuery,
            exchange.requestHeaders.getFirst("Authorization"), exchange.requestHeaders.getFirst("User-Agent"),
            exchange.requestHeaders.getFirst("Content-Type"), exchange.requestBody.readAllBytes(),
        )
        requests += recorded
        val route = routes["${recorded.method} ${recorded.path}"]
        val reply = route?.invoke(recorded) ?: json(404, """{"success":false,"error":{"code":"not_found","message":"不存在"}}""")
        try {
            if (reply.delayMs > 0) Thread.sleep(reply.delayMs)
            exchange.responseHeaders.add("Content-Type", reply.contentType)
            // contentLength 比实际正文长时模拟「响应头到了、正文中途断开」
            exchange.sendResponseHeaders(reply.status, reply.contentLength ?: reply.body.size.toLong().takeIf { it > 0 } ?: -1)
            if (reply.contentLength != null) {
                // 先把响应头和半截正文真正发出去，再停住不发剩下的
                exchange.responseBody.write(reply.body)
                exchange.responseBody.flush()
                Thread.sleep(3_000)
            }
            exchange.responseBody.use { it.write(reply.body) }
        } catch (_: Exception) {
            // 客户端已超时断开
        } finally {
            exchange.close()
        }
    }

    private fun json(status: Int, body: String, delayMs: Long = 0) = Reply(status, body.toByteArray(Charsets.UTF_8), delayMs = delayMs)
    private fun ok(data: String) = json(200, """{"success":true,"data":$data}""")

    private val author = """{"id":"1024","nickname":"喵喵","avatarUrl":null,"mcName":"Steve"}"""
    private val postJson = """{"id":"88","kind":"moment","title":null,"author":$author,"content":"今天的日落","contentTruncated":false,
        "images":[],"likeCount":3,"commentCount":1,"likedByMe":false,"pinned":false,"createdAt":"2026-12-13T05:09:00.000Z"}"""

    private fun api(session: CommunitySession, timeouts: CommunityApi.Timeouts = CommunityApi.Timeouts()) = CommunityApi(
        "$base/", CommunityApi.userAgent("0.2.5", "26.3"), { session.token }, session::onUnauthorized, log, timeouts,
    )

    private fun <T> CompletableFuture<ApiResult<T>>.ok(): T {
        val result = get(10, TimeUnit.SECONDS)
        assertTrue(result is ApiResult.Ok, "期望成功，实际 $result")
        return (result as ApiResult.Ok).data
    }

    @Test
    fun `device login then browse, like, comment and publish`() {
        val polls = AtomicInteger()
        routes["POST /api/mod/v1/auth/device"] = {
            ok("""{"deviceCode":"$deviceCode","userCode":"F7EA-VH2R","verifyUrl":"$base/mod/link?code=F7EA-VH2R","expiresIn":600,"interval":5}""")
        }
        routes["POST /api/mod/v1/auth/token"] = {
            if (polls.incrementAndGet() == 1) ok("""{"status":"pending","interval":5}""")
            else ok("""{"status":"ok","token":"$token","user":$author}""")
        }
        routes["GET /api/mod/v1/me"] = { ok("""{"user":$author,"canPublish":true}""") }
        routes["GET /api/mod/v1/feed"] = { ok("""{"posts":[$postJson],"nextCursor":"MTc2NTU"}""") }
        routes["POST /api/mod/v1/posts/88/like"] = { ok("""{"liked":true,"likeCount":4}""") }
        routes["POST /api/mod/v1/posts/88/comments"] = { r ->
            val body = JsonParser.parseString(r.body.toString(Charsets.UTF_8)).asJsonObject
            ok("""{"comment":{"id":"510","author":$author,"content":${body["content"]},"removed":false,"replyTo":{"id":"501","nickname":"喵喵"},
                "floorNumber":null,"images":[],"createdAt":"2026-12-13T05:11:00.000Z"}}""")
        }
        routes["POST /api/mod/v1/posts"] = { ok("""{"post":$postJson,"deduplicated":false}""") }

        val store = TokenStore(dir.resolve("config/tslmod/community-token"))
        val session = CommunitySession(store, log, direct)
        val api = api(session)
        var now = 0L
        val login = DeviceLogin { now }

        val gen = login.begin()!!
        login.onDeviceCode(gen, api.requestDeviceCode(CommunityApi.clientName("0.2.5", "26.3")).get(10, TimeUnit.SECONDS))
        assertEquals("F7EA-VH2R", (login.state as DeviceLogin.State.Waiting).userCode)
        while (login.state is DeviceLogin.State.Waiting) {
            now += 1_000
            val code = login.pollDue() ?: continue
            login.onPoll(gen, api.pollToken(code).get(10, TimeUnit.SECONDS))
        }
        val success = login.state as DeviceLogin.State.Success
        assertEquals(2, polls.get())
        session.signIn(success.token, success.user)
        assertEquals(token, Files.readString(store.file))

        val me = api.me().ok()
        assertTrue(me.canPublish)
        val feed = api.feed(FeedChannel.MOMENT, null).ok()
        assertEquals("88", feed.items.single().id)
        assertEquals(LikeResult(true, 4), api.like("88", true).ok())
        val requestId = RequestIds.generate("c")
        assertEquals("游戏里发的评论", api.comment("88", "游戏里发的评论", "501", requestId).ok().content)

        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3, 0, 0x0d, 0x0a, 0x2d, 0x2d)
        val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte(), 9, 8, 7)
        val images = listOf(dir.resolve("shot.png") to png, dir.resolve("photo.jpg") to jpeg).map { (path, bytes) ->
            Files.write(path, bytes)
            (CommunityImages.inspect(path) as CommunityImages.Check.Ok).image
        }
        val publishId = RequestIds.generate("p")
        assertFalse(api.publish("游戏里的截图", images, publishId).ok().deduplicated)

        // ---- 鉴权头与 UA ----
        val ua = "TSLmod/0.2.5 (Minecraft 26.3)"
        for (r in requests) {
            assertEquals(ua, r.userAgent, r.path)
            if (r.path.endsWith("/auth/device") || r.path.endsWith("/auth/token")) assertNull(r.authorization, "匿名接口不带令牌：${r.path}")
            else assertEquals("Bearer $token", r.authorization, r.path)
        }
        assertEquals(listOf("GET /api/mod/v1/feed?limit=20&kind=moment"),
            requests.filter { it.path.endsWith("/feed") }.map { "${it.method} ${it.path}?${it.query}" })

        // ---- 请求体 ----
        val device = JsonParser.parseString(requests.first().body.toString(Charsets.UTF_8)).asJsonObject
        assertEquals("TSLmod 0.2.5 · Fabric 26.3", device["clientName"].asString)
        for (r in requests) {
            val text = r.body.toString(Charsets.ISO_8859_1)
            assertFalse(text.contains(token), "令牌不能出现在请求体：${r.path}")
            if (!r.path.endsWith("/auth/token")) assertFalse(text.contains(deviceCode), "设备码只发给 /auth/token：${r.path}")
        }
        val comment = JsonParser.parseString(requests.single { it.path.endsWith("/comments") }.body.toString(Charsets.UTF_8)).asJsonObject
        assertEquals("501", comment["replyToId"].asString)
        assertEquals(requestId, comment["requestId"].asString)
        assertEquals("""{"liked":true}""", requests.single { it.path.endsWith("/like") }.body.toString(Charsets.UTF_8))

        val publish = requests.single { it.path == "/api/mod/v1/posts" }
        val boundary = publish.contentType!!.substringAfter("multipart/form-data; boundary=")
        assertTrue(boundary.isNotEmpty() && boundary != publish.contentType)
        val parts = multipart(publish.body, boundary)
        assertEquals(listOf("kind", "content", "requestId", "images", "images"), parts.map { it.name })
        assertEquals("moment", parts[0].text); assertEquals("游戏里的截图", parts[1].text); assertEquals(publishId, parts[2].text)
        assertEquals(listOf("image-1.png", "image-2.jpg"), parts.drop(3).map { it.filename })
        assertEquals(listOf("image/png", "image/jpeg"), parts.drop(3).map { it.contentType })
        assertArrayEquals(png, parts[3].data); assertArrayEquals(jpeg, parts[4].data)

        // ---- 日志 ----
        assertTrue(logs.isNotEmpty())
        assertTrue(logs.any { it.contains("POST /auth/token -> 200") })
        for (line in logs) {
            assertFalse(line.contains(token) || line.contains("Zq9xxxx"), "日志泄露令牌：$line")
            assertFalse(line.contains(deviceCode), "日志泄露设备码：$line")
        }
    }

    @Test
    fun `401 drops the local token and logout always clears it`() {
        routes["GET /api/mod/v1/me"] = { json(401, """{"success":false,"error":{"code":"unauthorized","message":"登录已失效，请在游戏里重新登录。"}}""") }
        val store = TokenStore(dir.resolve("community-token"))
        store.write(Secret(token))
        val session = CommunitySession(store, log, direct)
        val api = api(session)
        val result = api.me().get(10, TimeUnit.SECONDS)
        assertTrue((result as ApiResult.Failure).unauthorized)
        assertEquals(UiText.key(CommunityText.ERROR_UNAUTHORIZED), CommunityText.error(result))
        assertNull(session.token); assertTrue(session.expired)
        assertFalse(Files.exists(store.file))
        // 未登录时不发请求，直接按 401 处理
        assertTrue((api.feed(FeedChannel.ALL, null).get(10, TimeUnit.SECONDS) as ApiResult.Failure).unauthorized)
        assertEquals(1, requests.size)

        // 令牌已失效时退出：服务端 401，本地照样清掉，且不算「登录已失效」
        routes["POST /api/mod/v1/auth/logout"] = { json(401, """{"success":false,"error":{"code":"unauthorized","message":"x"}}""") }
        session.signIn(Secret(token), Author("1", "a", null, null))
        session.logout(api).get(10, TimeUnit.SECONDS)
        assertNull(session.token); assertFalse(session.expired)

        routes["POST /api/mod/v1/auth/logout"] = { json(500, "oops") }
        session.signIn(Secret(token), Author("1", "a", null, null))
        session.logout(api).get(10, TimeUnit.SECONDS)
        assertNull(session.token)
        assertFalse(Files.exists(store.file))
        assertEquals("Bearer $token", requests.last().authorization)

        // 官网连不上也照样清掉
        session.signIn(Secret(token), Author("1", "a", null, null))
        server.stop(0)
        session.logout(api).get(30, TimeUnit.SECONDS)
        assertNull(session.token)
        assertFalse(Files.exists(store.file))
    }

    @Test
    fun `timed out comment is resent once with the same request id`() {
        val attempts = AtomicInteger()
        routes["POST /api/mod/v1/posts/88/comments"] = {
            if (attempts.incrementAndGet() == 1) json(200, "{}", delayMs = 1_500)
            else ok("""{"comment":{"id":"510","author":$author,"content":"hi","removed":false,"replyTo":null,"floorNumber":null,"images":[],"createdAt":""}}""")
        }
        val session = CommunitySession(TokenStore(dir.resolve("t")), log, direct)
        session.signIn(Secret(token), Author("1", "a", null, null))
        val api = api(session, CommunityApi.Timeouts(request = Duration.ofMillis(400)))
        val id = RequestIds.generate("c")
        assertEquals("510", api.comment("88", "hi", null, id).ok().id)
        val ids = requests.filter { it.path.endsWith("/comments") }.map {
            JsonParser.parseString(it.body.toString(Charsets.UTF_8)).asJsonObject["requestId"].asString
        }
        assertEquals(listOf(id, id), ids)
        assertTrue(logs.any { it.contains("HttpTimeoutException") })
    }

    @Test
    fun `images are fetched anonymously and cancelled requests stop`() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47)
        routes["GET /api/mod/v1/img"] = { r ->
            if (r.query == "src=a&w=512") Reply(200, png, "image/png") else json(404, """{"success":false,"error":{"code":"not_found","message":"图片不存在"}}""")
        }
        routes["GET /api/mod/v1/feed"] = { json(200, "{}", delayMs = 3_000) }
        val session = CommunitySession(TokenStore(dir.resolve("t")), log, direct)
        session.signIn(Secret(token), Author("1", "a", null, null))
        val api = api(session)
        assertArrayEquals(png, api.image("$base/api/mod/v1/img?src=a&w=512").ok())
        assertNull(requests.single().authorization, "图片代理不带令牌")
        assertEquals(ApiResult.Failure(404, "not_found", "图片不存在"), api.image("$base/api/mod/v1/img?src=b&w=512").get(10, TimeUnit.SECONDS))
        assertEquals("bad_url", (api.image("file:///etc/passwd").get() as ApiResult.Failure).code)
        assertEquals("not_found", (api.post("../admin").get() as ApiResult.Failure).code, "帖子 id 只接受数字")

        val scope = RequestScope()
        val slow = api.feed(FeedChannel.ALL, null)
        scope.track(slow)
        scope.cancel()
        assertTrue(slow.isCancelled)
    }

    @Test
    fun `401 headers drop the token even if the body breaks, without resending`() {
        routes["POST /api/mod/v1/posts/88/comments"] = { Reply(401, "{\"success\":false".toByteArray(), contentLength = 1000) }
        val store = TokenStore(dir.resolve("t"))
        val session = CommunitySession(store, log, direct)
        session.signIn(Secret(token), Author("1", "a", null, null))
        val api = api(session, CommunityApi.Timeouts(request = Duration.ofMillis(600)))
        val result = api.comment("88", "hi", null, RequestIds.generate("c")).get(10, TimeUnit.SECONDS)
        assertTrue((result as ApiResult.Failure).unauthorized, "$result")
        assertNull(session.token); assertTrue(session.expired)
        assertFalse(Files.exists(store.file))
        assertEquals(1, requests.count { it.path.endsWith("/comments") }, "401 之后不再重发")
    }

    @Test
    fun `a stalled response body times out and is retried with the same request id`() {
        val attempts = AtomicInteger()
        routes["POST /api/mod/v1/posts/88/comments"] = {
            if (attempts.incrementAndGet() == 1) Reply(200, "{\"success\":true".toByteArray(), contentLength = 1000)
            else ok("""{"comment":{"id":"511","author":$author,"content":"hi","removed":false,"replyTo":null,"floorNumber":null,"images":[],"createdAt":""}}""")
        }
        val session = CommunitySession(TokenStore(dir.resolve("t")), log, direct)
        session.signIn(Secret(token), Author("1", "a", null, null))
        val api = api(session, CommunityApi.Timeouts(request = Duration.ofMillis(600)))
        val id = RequestIds.generate("c")
        assertEquals("511", api.comment("88", "hi", null, id).ok().id)
        assertEquals(listOf(id, id), requests.filter { it.path.endsWith("/comments") }.map {
            JsonParser.parseString(it.body.toString(Charsets.UTF_8)).asJsonObject["requestId"].asString
        })
    }

    @Test
    fun `logout revokes the token it started with and never touches a newer login`() {
        routes["POST /api/mod/v1/auth/logout"] = { json(200, """{"success":true,"data":{"revoked":true}}""", delayMs = 600) }
        val store = TokenStore(dir.resolve("t"))
        val session = CommunitySession(store, log, direct)
        val tokenA = Secret(token)
        val tokenB = Secret("tslmod_" + "B".repeat(43))
        session.signIn(tokenA, Author("1", "a", null, null))
        val api = api(session)
        val pending = session.logout(api)
        Thread.sleep(150)
        session.signIn(tokenB, Author("2", "b", null, null)) // 退出请求还在途时换号登录
        assertTrue(pending.get(10, TimeUnit.SECONDS))
        assertEquals(tokenB, session.token, "新登录不受旧的退出影响")
        assertEquals(tokenB.value, Files.readString(store.file))
        assertFalse(session.expired)
        assertEquals("Bearer ${tokenA.value}", requests.single { it.path.endsWith("/auth/logout") }.authorization, "吊销的是发起退出时的令牌")
    }

    @Test
    fun `logout reports when the local token file could not be removed`() {
        routes["POST /api/mod/v1/auth/logout"] = { json(200, """{"success":true,"data":{"revoked":true}}""") }
        val store = TokenStore(dir.resolve("t"))
        val session = CommunitySession(store, log, direct)
        session.signIn(Secret(token), Author("1", "a", null, null))
        // 把令牌文件换成删不掉的非空目录，模拟本地删除失败
        Files.delete(store.file)
        Files.createDirectories(store.file.resolve("x"))
        assertFalse(session.logout(api(session)).get(10, TimeUnit.SECONDS))
        assertNull(session.token)
        assertTrue(logs.any { it.contains("无法删除本地社区令牌") })
    }

    @Test
    fun `closing the screen during logout still clears the local token`() {
        routes["POST /api/mod/v1/auth/logout"] = { json(200, """{"success":true,"data":{"revoked":true}}""", delayMs = 800) }
        val store = TokenStore(dir.resolve("t"))
        val session = CommunitySession(store, log, direct)
        session.signIn(Secret(token), Author("1", "a", null, null))
        val api = api(session)
        val scope = RequestScope()
        val pending = session.logout(api)
        scope.track(pending)
        scope.cancel() // 界面在服务端响应前关掉
        assertTrue(pending.isCancelled)
        val deadline = System.currentTimeMillis() + 10_000
        while (session.token != null && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertNull(session.token)
        assertFalse(session.expired)
        assertFalse(Files.exists(store.file))
        assertEquals(1, requests.count { it.path.endsWith("/auth/logout") }, "吊销请求照常发出")
    }

    private class Part(val name: String, val filename: String?, val contentType: String?, val data: ByteArray) {
        val text get() = data.toString(Charsets.UTF_8)
    }

    private fun multipart(body: ByteArray, boundary: String): List<Part> {
        val text = body.toString(Charsets.ISO_8859_1)
        assertTrue(text.endsWith("--$boundary--\r\n"))
        return text.split("--$boundary").drop(1).dropLast(1).map { raw ->
            assertTrue(raw.startsWith("\r\n") && raw.endsWith("\r\n"))
            val content = raw.removePrefix("\r\n").removeSuffix("\r\n")
            val headers = content.substringBefore("\r\n\r\n").split("\r\n")
            val disposition = headers.first { it.startsWith("Content-Disposition:") }
            Part(
                Regex("name=\"([^\"]*)\"").find(disposition)!!.groupValues[1],
                Regex("filename=\"([^\"]*)\"").find(disposition)?.groupValues?.get(1),
                headers.firstOrNull { it.startsWith("Content-Type:") }?.substringAfter(": "),
                content.substringAfter("\r\n\r\n").toByteArray(Charsets.ISO_8859_1),
            )
        }
    }
}
