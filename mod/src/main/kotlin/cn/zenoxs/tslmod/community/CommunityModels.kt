package cn.zenoxs.tslmod.community

/**
 * 敏感字符串（模组令牌、设备码）。`toString` 永远打码：即使被意外拼进日志、异常信息或崩溃报告也不会泄露原文。
 */
class Secret(val value: String) {
    override fun toString() = "Secret(***)"
    override fun equals(other: Any?) = other is Secret && other.value == value
    override fun hashCode() = value.hashCode()
}

/** 接口契约 3.1 `Author`。 */
data class Author(val id: String, val nickname: String, val avatarUrl: String?, val mcName: String?)

/** 接口契约 3.1 `Image`：`w`/`h` 是原图展示版尺寸，只用来预留宽高比。 */
data class ImageRef(val thumb: String, val full: String, val w: Int, val h: Int)

data class Post(
    val id: String,
    val kind: String,
    val title: String?,
    val author: Author,
    val content: String,
    val contentTruncated: Boolean,
    val images: List<ImageRef>,
    val likeCount: Int,
    val commentCount: Int,
    val likedByMe: Boolean,
    val pinned: Boolean,
    val createdAt: String,
)

data class ReplyTarget(val id: String, val nickname: String)

/** 一级评论带 [replyCount] 与至多 3 条 [replies]；楼内回复两者为 0 / 空。 */
data class Comment(
    val id: String,
    val author: Author,
    val content: String,
    val removed: Boolean,
    val replyTo: ReplyTarget?,
    val floorNumber: Int?,
    val images: List<ImageRef>,
    val createdAt: String,
    val replyCount: Int = 0,
    val replies: List<Comment> = emptyList(),
)

data class Me(val user: Author, val canPublish: Boolean)

/** 一页列表；[nextCursor] 为 null 表示没有更多。 */
data class Page<T>(val items: List<T>, val nextCursor: String?, val totalCount: Int? = null)

data class DeviceCode(val deviceCode: Secret, val userCode: String, val verifyUrl: String, val expiresIn: Int, val interval: Int)

/** `POST /auth/token` 的五种结果（HTTP 都是 200，按 `data.status` 区分）。 */
sealed interface TokenPoll {
    data class Pending(val interval: Int) : TokenPoll
    data class SlowDown(val interval: Int) : TokenPoll
    data class Ok(val token: Secret, val user: Author) : TokenPoll
    data object Denied : TokenPoll
    data object Expired : TokenPoll
}

data class LikeResult(val liked: Boolean, val likeCount: Int)

data class PublishResult(val post: Post, val deduplicated: Boolean)

/**
 * 频道切换，对应 feed 的 `kind`（契约 3.3）：全部（混合流，缺省）/ 动态 / 长帖 / 委托 / 征集 / 纪录。
 * 委托、征集频道服务端只列进行中的，为空时用各自的文案。
 */
enum class FeedChannel(val kind: String?, val labelKey: String, val emptyKey: String = CommunityText.EMPTY) {
    ALL(null, CommunityText.CHANNEL_ALL),
    MOMENT("moment", CommunityText.CHANNEL_MOMENT),
    THREAD("thread", CommunityText.CHANNEL_THREAD),
    COMMISSION("commission", CommunityText.CHANNEL_COMMISSION, CommunityText.EMPTY_COMMISSION),
    COLLECTION("collection", CommunityText.CHANNEL_COLLECTION, CommunityText.EMPTY_COLLECTION),
    RECORD("record", CommunityText.CHANNEL_RECORD),
}

/** 帖子类型小标签：动态与未知类型不显示；委托用暖色强调。 */
enum class PostKindTag(val kind: String, val labelKey: String, val warm: Boolean = false) {
    THREAD("thread", CommunityText.CHANNEL_THREAD),
    COMMISSION("commission", CommunityText.CHANNEL_COMMISSION, warm = true),
    COLLECTION("collection", CommunityText.CHANNEL_COLLECTION),
    RECORD("record", CommunityText.CHANNEL_RECORD);

    companion object {
        fun of(kind: String): PostKindTag? = entries.firstOrNull { it.kind == kind }
    }
}

/** 请求结果：成功、服务端错误外壳（或非 JSON 的 HTTP 错误）、网络层失败。 */
sealed interface ApiResult<out T> {
    data class Ok<T>(val data: T) : ApiResult<T>

    data class Failure(val status: Int, val code: String, val message: String?) : ApiResult<Nothing> {
        val unauthorized get() = status == 401 || code == "unauthorized"
        val rateLimited get() = status == 429 || code == "rate_limited"
        val notFound get() = status == 404 || code == "not_found"
    }

    /** 连接失败、超时或被取消；[timeout] 为 true 时可以用同一个 requestId 重发。 */
    data class NetworkError(val timeout: Boolean, val reason: String) : ApiResult<Nothing>
}

/** 界面文案：要么是语言文件里的键（带参数），要么是服务端给的原文。 */
sealed interface UiText {
    data class Key(val key: String, val args: List<Any> = emptyList()) : UiText
    data class Raw(val text: String) : UiText

    companion object {
        fun key(key: String, vararg args: Any): UiText = Key(key, args.toList())
    }
}
