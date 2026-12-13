package cn.zenoxs.tslmod.community

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 逐个解析接口契约（T-496 mod-api-v1）里的 JSON 示例。 */
class CommunityJsonTest {
    private fun <T> ok(result: ApiResult<T>): T {
        assertTrue(result is ApiResult.Ok, "期望成功，实际 $result")
        return (result as ApiResult.Ok).data
    }

    @Test
    fun `device code sample`() {
        val body = """{
  "success": true,
  "data": {
    "deviceCode": "RbmDdQjtfs62E9GC0WsgLkMJ5OeywNYSNGcelsnEJEg",
    "userCode": "F7EA-VH2R",
    "verifyUrl": "https://zenoxs.cn/mod/link?code=F7EA-VH2R",
    "expiresIn": 600,
    "interval": 5
  }
}"""
        val code = ok(CommunityJson.envelope(200, body, CommunityJson::deviceCode))
        assertEquals("RbmDdQjtfs62E9GC0WsgLkMJ5OeywNYSNGcelsnEJEg", code.deviceCode.value)
        assertEquals("F7EA-VH2R", code.userCode)
        assertEquals("https://zenoxs.cn/mod/link?code=F7EA-VH2R", code.verifyUrl)
        assertEquals(600, code.expiresIn)
        assertEquals(5, code.interval)
        assertFalse(code.toString().contains("RbmDdQ"), "设备码不能出现在 toString 里")
    }

    @Test
    fun `token poll samples`() {
        val ok = ok(CommunityJson.envelope(200, """{
  "success": true,
  "data": {
    "status": "ok",
    "token": "tslmod_Xq3abcdefghijklmnopqrstuvwxyz0123456789ABCDEFG",
    "user": {
      "id": "1024",
      "nickname": "喵喵",
      "avatarUrl": "https://zenoxs.cn/api/mod/v1/img?src=%2Fapi%2Favatar%2F0f3c&w=256",
      "mcName": "Steve"
    }
  }
}""", CommunityJson::tokenPoll))
        ok as TokenPoll.Ok
        assertEquals("tslmod_Xq3abcdefghijklmnopqrstuvwxyz0123456789ABCDEFG", ok.token.value)
        assertEquals(Author("1024", "喵喵", "https://zenoxs.cn/api/mod/v1/img?src=%2Fapi%2Favatar%2F0f3c&w=256", "Steve"), ok.user)
        assertFalse(ok.toString().contains("tslmod_"), "令牌不能出现在 toString 里")

        fun poll(json: String) = ok(CommunityJson.envelope(200, """{"success":true,"data":$json}""", CommunityJson::tokenPoll))
        assertEquals(TokenPoll.Pending(5), poll("""{"status":"pending","interval":5}"""))
        assertEquals(TokenPoll.SlowDown(5), poll("""{"status":"slow_down","interval":5}"""))
        assertEquals(TokenPoll.Denied, poll("""{"status":"denied"}"""))
        assertEquals(TokenPoll.Expired, poll("""{"status":"expired"}"""))
        assertEquals(ApiResult.Failure(200, "bad_response", null),
            CommunityJson.envelope(200, """{"success":true,"data":{"status":"weird"}}""", CommunityJson::tokenPoll))
        // 形状不对的令牌不进入会话，错误里也不带原值
        val bad = CommunityJson.envelope(200, """{"success":true,"data":{"status":"ok","token":"oops secret","user":{"id":"1","nickname":"a"}}}""", CommunityJson::tokenPoll)
        assertEquals(ApiResult.Failure(200, "bad_response", null), bad)
    }

    @Test
    fun `me sample`() {
        val me = ok(CommunityJson.envelope(200,
            """{ "success": true, "data": { "user": { "id": "1024", "nickname": "喵喵", "avatarUrl": "…", "mcName": "Steve" }, "canPublish": true } }""",
            CommunityJson::me))
        assertEquals(Me(Author("1024", "喵喵", "…", "Steve"), true), me)
        val noAvatar = ok(CommunityJson.envelope(200,
            """{"success":true,"data":{"user":{"id":"7","nickname":"Bot","avatarUrl":null,"mcName":null},"canPublish":false}}""", CommunityJson::me))
        assertNull(noAvatar.user.avatarUrl); assertNull(noAvatar.user.mcName); assertFalse(noAvatar.canPublish)
    }

    @Test
    fun `feed sample with author and image objects`() {
        val body = """{ "success": true, "data": { "posts": [ { "id": "88", "kind": "moment", "title": null,
            "author": { "id": "1024", "nickname": "喵喵", "avatarUrl": "https://zenoxs.cn/api/mod/v1/img?src=…&w=256", "mcName": "Steve" },
            "content": "今天的日落", "contentTruncated": false,
            "images": [ { "thumb": "https://zenoxs.cn/api/mod/v1/img?src=…&w=512", "full": "https://zenoxs.cn/api/mod/v1/img?src=…&w=1024", "w": 1920, "h": 1080 } ],
            "likeCount": 3, "commentCount": 1, "likedByMe": false, "pinned": false, "createdAt": "2026-12-13T05:09:00.000Z" } ],
            "nextCursor": "MTc2NTU…" } }"""
        val page = ok(CommunityJson.envelope(200, body, CommunityJson::feed))
        assertEquals("MTc2NTU…", page.nextCursor)
        val post = page.items.single()
        assertEquals(Post("88", "moment", null, Author("1024", "喵喵", "https://zenoxs.cn/api/mod/v1/img?src=…&w=256", "Steve"),
            "今天的日落", false,
            listOf(ImageRef("https://zenoxs.cn/api/mod/v1/img?src=…&w=512", "https://zenoxs.cn/api/mod/v1/img?src=…&w=1024", 1920, 1080)),
            3, 1, false, false, "2026-12-13T05:09:00.000Z"), post)

        val last = ok(CommunityJson.envelope(200, """{"success":true,"data":{"posts":[],"nextCursor":null}}""", CommunityJson::feed))
        assertTrue(last.items.isEmpty()); assertNull(last.nextCursor)
    }

    @Test
    fun `post detail sample`() {
        val post = ok(CommunityJson.envelope(200, """{"success":true,"data":{"post":{"id":"90","kind":"thread","title":"长帖标题",
            "author":{"id":"1","nickname":"a","avatarUrl":null,"mcName":null},"content":"全文","contentTruncated":false,"images":[],
            "likeCount":0,"commentCount":0,"likedByMe":true,"pinned":false,"createdAt":"2026-12-13T05:09:00.000Z"}}}""", CommunityJson::postDetail))
        assertEquals("长帖标题", post.title); assertTrue(post.likedByMe)
    }

    @Test
    fun `comments sample with replies`() {
        val body = """{
  "success": true,
  "data": {
    "comments": [
      { "id": "501", "author": { "id": "1024", "nickname": "喵喵", "avatarUrl": null, "mcName": null }, "content": "好看！", "removed": false, "replyTo": null, "floorNumber": null, "images": [], "createdAt": "2026-12-13T05:09:00.000Z",
        "replyCount": 4,
        "replies": [ { "id": "509", "author": { "id": "2", "nickname": "汪汪", "avatarUrl": null, "mcName": null }, "content": "同感", "removed": false, "replyTo": { "id": "501", "nickname": "喵喵" }, "floorNumber": null, "images": [], "createdAt": "2026-12-13T05:10:00.000Z" } ] }
    ],
    "nextCursor": null,
    "totalCount": 6
  }
}"""
        val page = ok(CommunityJson.envelope(200, body, CommunityJson::comments))
        assertEquals(6, page.totalCount); assertNull(page.nextCursor)
        val root = page.items.single()
        assertEquals("501", root.id); assertEquals(4, root.replyCount); assertEquals("好看！", root.content)
        val reply = root.replies.single()
        assertEquals(ReplyTarget("501", "喵喵"), reply.replyTo)
        assertEquals("同感", reply.content)

        val removed = ok(CommunityJson.envelope(200, """{"success":true,"data":{"comments":[{"id":"7","author":{"id":"1","nickname":"x"},
            "content":"","removed":true,"replyTo":null,"floorNumber":2,"images":[],"createdAt":"","replyCount":1,"replies":[]}],"nextCursor":"c2","totalCount":1}}""",
            CommunityJson::comments)).items.single()
        assertTrue(removed.removed); assertEquals(2, removed.floorNumber)
    }

    @Test
    fun `like, comment and publish samples`() {
        assertEquals(LikeResult(true, 4), ok(CommunityJson.envelope(200, """{"success":true,"data":{ "liked": true, "likeCount": 4 }}""", CommunityJson::like)))
        val comment = ok(CommunityJson.envelope(200, """{"success":true,"data":{"comment":{"id":"510","author":{"id":"1024","nickname":"喵喵","avatarUrl":null,"mcName":"Steve"},
            "content":"游戏里发的评论","removed":false,"replyTo":{"id":"501","nickname":"喵喵"},"floorNumber":null,"images":[],"createdAt":"2026-12-13T05:11:00.000Z"}}}""",
            CommunityJson::commentCreated))
        assertEquals("游戏里发的评论", comment.content); assertEquals(0, comment.replyCount)

        // 契约示例里的 post 不带作者等字段：宽松解析，不算坏响应
        val published = ok(CommunityJson.envelope(200,
            """{ "success": true, "data": { "post": { "id": "90", "kind": "moment", "title": null, "content": "游戏里的截图", "images": [ { "thumb": "…", "full": "…", "w": 1600, "h": 900 } ] }, "deduplicated": false } }""",
            CommunityJson::published))
        assertEquals("90", published.post.id); assertFalse(published.deduplicated)
        assertEquals(listOf(ImageRef("…", "…", 1600, 900)), published.post.images)
    }

    @Test
    fun `error envelopes`() {
        val unauthorized = CommunityJson.envelope(401,
            """{ "success": false, "error": { "code": "unauthorized", "message": "登录已失效，请在游戏里重新登录。" } }""", CommunityJson::me)
        assertEquals(ApiResult.Failure(401, "unauthorized", "登录已失效，请在游戏里重新登录。"), unauthorized)
        assertTrue((unauthorized as ApiResult.Failure).unauthorized)
        val limited = CommunityJson.envelope(429, """{"success":false,"error":{"code":"rate_limited","message":"操作太快了，歇一会儿再试。"}}""", CommunityJson::me)
        assertTrue((limited as ApiResult.Failure).rateLimited)
        val forbidden = CommunityJson.envelope(403, """{"success":false,"error":{"code":"forbidden","message":"通过入服审核后才能发布动态"}}""", CommunityJson::me)
        assertEquals(UiText.Raw("通过入服审核后才能发布动态"), CommunityText.error(forbidden))
        assertEquals(ApiResult.Failure(409, "already_exists", "已存在"),
            CommunityJson.envelope(409, """{"success":false,"error":{"code":"already_exists","message":"已存在"}}""", CommunityJson::me))
        // 反向代理给的 HTML 错误页
        assertEquals(ApiResult.Failure(413, "http_413", null), CommunityJson.envelope(413, "<html>Too Large</html>", CommunityJson::me))
        assertEquals(ApiResult.Failure(502, "server_error", null), CommunityJson.envelope(502, "", CommunityJson::me))
        assertEquals(ApiResult.Failure(401, "unauthorized", null), CommunityJson.envelope(401, null, CommunityJson::me))
        // success 但 data 缺字段
        assertEquals(ApiResult.Failure(200, "bad_response", null), CommunityJson.envelope(200, """{"success":true,"data":{}}""", CommunityJson::me))
        assertEquals(ApiResult.Failure(200, "bad_response", null), CommunityJson.envelope(200, """{"success":true}""", CommunityJson::me))
    }

    @Test
    fun `error text mapping`() {
        assertEquals(UiText.key(CommunityText.ERROR_UNAUTHORIZED), CommunityText.error(ApiResult.Failure(401, "unauthorized", "服务端文案")))
        assertEquals(UiText.key(CommunityText.ERROR_RATE_LIMITED), CommunityText.error(ApiResult.Failure(429, "rate_limited", "x")))
        assertEquals(UiText.key(CommunityText.ERROR_NETWORK), CommunityText.error(ApiResult.NetworkError(true, "HttpTimeoutException")))
        assertEquals(UiText.key(CommunityText.ERROR_GENERIC), CommunityText.error(ApiResult.Failure(500, "server_error", null)))
        assertEquals(UiText.key(CommunityText.ERROR_GENERIC), CommunityText.error(ApiResult.Failure(500, "server_error", "  ")))
        assertEquals(UiText.Raw("游戏里只能发动态或长帖"), CommunityText.error(ApiResult.Failure(400, "validation_error", "游戏里只能发动态或长帖")))
    }
}
