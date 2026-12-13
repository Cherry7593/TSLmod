package cn.zenoxs.tslmod.community

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive

/**
 * `/api/mod/v1` 响应解析：先拆 1.1 节的外壳，再按各接口的 `data` 形状取字段。
 * 字段缺失或类型不对时按宽松默认值处理（数字 0、布尔 false、可空字段 null），只有必需的 id / 结构缺失才算坏响应。
 */
object CommunityJson {
    /** 坏响应：外壳是 success 但 data 形状不对。 */
    class BadResponse(message: String) : RuntimeException(message)

    fun <T> envelope(status: Int, body: String?, parse: (JsonObject) -> T): ApiResult<T> {
        val root = try {
            body?.let { JsonParser.parseString(it) as? JsonObject }
        } catch (_: RuntimeException) {
            null
        }
        val success = (root?.get("success") as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean
        if (root != null && success == true && status in 200..299) {
            val data = root["data"] as? JsonObject ?: return ApiResult.Failure(status, "bad_response", null)
            return try {
                ApiResult.Ok(parse(data))
            } catch (_: RuntimeException) {
                // BadResponse 与 Gson 取值时的类型 / 数字格式异常都算坏响应
                ApiResult.Failure(status, "bad_response", null)
            }
        }
        val error = root?.get("error") as? JsonObject
        val code = error?.let { str(it, "code") }?.takeIf { it.isNotBlank() } ?: fallbackCode(status)
        val message = error?.let { str(it, "message") }
        return ApiResult.Failure(status, code, message)
    }

    /** 非 JSON 的错误（反向代理 413 / 502 等）按状态码给出与契约一致的 code。 */
    private fun fallbackCode(status: Int) = when (status) {
        400 -> "validation_error"
        401 -> "unauthorized"
        403 -> "forbidden"
        404 -> "not_found"
        409 -> "conflict"
        429 -> "rate_limited"
        503 -> "feature_unavailable"
        in 500..599 -> "server_error"
        else -> "http_$status"
    }

    // ---- 各接口 data ----------------------------------------------------------------------------

    fun deviceCode(data: JsonObject) = DeviceCode(
        deviceCode = Secret(required(data, "deviceCode")),
        userCode = required(data, "userCode"),
        verifyUrl = required(data, "verifyUrl"),
        expiresIn = int(data, "expiresIn", 600),
        interval = int(data, "interval", 5),
    )

    fun tokenPoll(data: JsonObject): TokenPoll = when (val status = str(data, "status")) {
        "pending" -> TokenPoll.Pending(int(data, "interval", 5))
        "slow_down" -> TokenPoll.SlowDown(int(data, "interval", 5))
        // 形状不对的令牌按坏响应处理（错误里不带原值），不让它进入会话或写盘
        "ok" -> TokenPoll.Ok(Secret(required(data, "token").takeIf(TokenStore.TOKEN::matches) ?: throw BadResponse("令牌格式不正确")), author(obj(data, "user")))
        "denied" -> TokenPoll.Denied
        "expired" -> TokenPoll.Expired
        else -> throw BadResponse("未知的登录状态：$status")
    }

    fun me(data: JsonObject) = Me(author(obj(data, "user")), bool(data, "canPublish"))

    fun feed(data: JsonObject) = Page(array(data, "posts").map { post(it.asObj()) }, str(data, "nextCursor"))

    fun postDetail(data: JsonObject) = post(obj(data, "post"))

    fun comments(data: JsonObject) = Page(
        array(data, "comments").map { comment(it.asObj(), withReplies = true) },
        str(data, "nextCursor"),
        (data["totalCount"] as? JsonPrimitive)?.takeIf { it.isNumber }?.asInt,
    )

    fun commentCreated(data: JsonObject) = comment(obj(data, "comment"), withReplies = false)

    fun like(data: JsonObject) = LikeResult(bool(data, "liked"), int(data, "likeCount", 0))

    fun published(data: JsonObject) = PublishResult(post(obj(data, "post")), bool(data, "deduplicated"))

    // ---- 公共结构 -------------------------------------------------------------------------------

    fun author(o: JsonObject) = Author(
        id = required(o, "id"),
        nickname = str(o, "nickname") ?: "",
        avatarUrl = str(o, "avatarUrl"),
        mcName = str(o, "mcName"),
    )

    fun image(o: JsonObject): ImageRef {
        val thumb = str(o, "thumb")
        val full = str(o, "full")
        if (thumb == null && full == null) throw BadResponse("图片缺少地址")
        return ImageRef(thumb ?: full!!, full ?: thumb!!, int(o, "w", 0), int(o, "h", 0))
    }

    fun post(o: JsonObject) = Post(
        id = required(o, "id"),
        kind = str(o, "kind") ?: "moment",
        title = str(o, "title"),
        // 发帖接口的响应按契约示例可能不带作者：此时给空作者，界面上只在刷新后才展示它
        author = (o["author"] as? JsonObject)?.takeIf { it.has("id") }?.let(::author) ?: Author("", "", null, null),
        content = str(o, "content") ?: "",
        contentTruncated = bool(o, "contentTruncated"),
        images = images(o),
        likeCount = int(o, "likeCount", 0),
        commentCount = int(o, "commentCount", 0),
        likedByMe = bool(o, "likedByMe"),
        pinned = bool(o, "pinned"),
        createdAt = str(o, "createdAt") ?: "",
    )

    fun comment(o: JsonObject, withReplies: Boolean): Comment = Comment(
        id = required(o, "id"),
        author = author(obj(o, "author")),
        content = str(o, "content") ?: "",
        removed = bool(o, "removed"),
        replyTo = (o["replyTo"] as? JsonObject)?.let { ReplyTarget(required(it, "id"), str(it, "nickname") ?: "") },
        floorNumber = (o["floorNumber"] as? JsonPrimitive)?.takeIf { it.isNumber }?.asInt,
        images = images(o),
        createdAt = str(o, "createdAt") ?: "",
        replyCount = if (withReplies) int(o, "replyCount", 0) else 0,
        replies = if (withReplies) array(o, "replies").map { comment(it.asObj(), withReplies = false) } else emptyList(),
    )

    private fun images(o: JsonObject) = array(o, "images").map { image(it.asObj()) }

    // ---- 取值工具 -------------------------------------------------------------------------------

    private fun JsonElement.asObj() = this as? JsonObject ?: throw BadResponse("数组元素不是对象")

    private fun obj(o: JsonObject, key: String) = o[key] as? JsonObject ?: throw BadResponse("缺少 $key")

    private fun array(o: JsonObject, key: String) = o[key] as? JsonArray ?: JsonArray()

    /** 字符串字段；数字 id 也按字符串原样取出。 */
    fun str(o: JsonObject, key: String): String? = (o[key] as? JsonPrimitive)?.takeIf { it.isString || it.isNumber }?.asString

    private fun required(o: JsonObject, key: String) = str(o, key)?.takeIf { it.isNotEmpty() } ?: throw BadResponse("缺少 $key")

    private fun int(o: JsonObject, key: String, fallback: Int) =
        (o[key] as? JsonPrimitive)?.takeIf { it.isNumber }?.asNumber?.toLong()?.coerceIn(0, Int.MAX_VALUE.toLong())?.toInt() ?: fallback

    private fun bool(o: JsonObject, key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean ?: false
}
