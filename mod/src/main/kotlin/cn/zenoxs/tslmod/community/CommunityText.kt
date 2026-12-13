package cn.zenoxs.tslmod.community

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** 社区模块全部玩家向文案的语言键（定稿文案见 `assets/tslmod/lang/zh_cn.json`），以及文案选择逻辑。 */
object CommunityText {
    private const val P = "tslmod.community."

    const val KEY_OPEN = "key.tslmod.community"
    const val PAUSE_BUTTON = P + "pause_button"
    const val TITLE = P + "title"

    const val SIGNED_OUT = P + "signed_out"
    const val LOGIN = P + "login"
    const val LOGIN_TITLE = P + "login.title"
    const val LOGIN_HINT = P + "login.hint"
    const val LOGIN_CODE = P + "login.code"
    const val LOGIN_OPEN_BROWSER = P + "login.open_browser"
    const val LOGIN_COPY_URL = P + "login.copy_url"
    const val LOGIN_RETRY = P + "login.retry"
    const val LOGIN_COPIED = P + "login.copied"
    const val LOGIN_WAITING = P + "login.waiting"
    const val LOGIN_SUCCESS = P + "login.success"
    const val LOGIN_DENIED = P + "login.denied"
    const val LOGIN_EXPIRED = P + "login.expired"
    const val CANCEL = P + "cancel"

    const val ERROR_NETWORK = P + "error.network"
    const val ERROR_UNAUTHORIZED = P + "error.unauthorized"
    const val ERROR_RATE_LIMITED = P + "error.rate_limited"
    const val ERROR_GENERIC = P + "error.generic"

    const val CHANNEL_ALL = P + "channel.all"
    const val CHANNEL_MOMENT = P + "channel.moment"
    const val CHANNEL_THREAD = P + "channel.thread"
    const val CHANNEL_COMMISSION = P + "channel.commission"
    const val CHANNEL_COLLECTION = P + "channel.collection"
    const val CHANNEL_RECORD = P + "channel.record"

    const val REFRESH = P + "refresh"
    const val COMPOSE = P + "compose"
    const val LOGOUT = P + "logout"
    const val LOGOUT_CONFIRM = P + "logout.confirm"
    const val LOGOUT_YES = P + "logout.yes"
    const val LOGOUT_NO = P + "logout.no"

    const val LOADING = P + "loading"
    const val LOAD_MORE = P + "load_more"
    const val NO_MORE = P + "no_more"
    const val EMPTY = P + "empty"
    const val EMPTY_COMMISSION = P + "empty.commission"
    const val EMPTY_COLLECTION = P + "empty.collection"
    const val PINNED = P + "pinned"

    const val TIME_JUST_NOW = P + "time.just_now"
    const val TIME_MINUTES = P + "time.minutes"
    const val TIME_HOURS = P + "time.hours"
    const val TIME_DAYS = P + "time.days"

    const val LIKE = P + "like"
    const val LIKED = P + "liked"
    const val COMMENTS = P + "comments"
    const val EXPAND = P + "expand"
    const val IMAGE_FAILED = P + "image_failed"
    const val OPEN_IN_BROWSER = P + "open_in_browser"

    const val COMMENT_PLACEHOLDER = P + "comment.placeholder"
    const val SEND = P + "comment.send"
    const val REPLY = P + "comment.reply"
    const val REPLY_TO = P + "comment.reply_to"
    const val CANCEL_REPLY = P + "comment.cancel_reply"
    const val NO_COMMENTS = P + "comment.empty"
    const val COMMENT_REMOVED = P + "comment.removed"
    const val MORE_REPLIES = P + "comment.more_replies"
    const val COMMENT_SENT = P + "comment.sent"

    const val COMPOSE_TITLE = P + "compose.title"
    const val COMPOSE_PLACEHOLDER = P + "compose.placeholder"
    const val COMPOSE_REMAINING = P + "compose.remaining"
    const val ADD_IMAGE = P + "compose.add_image"
    const val RECENT_SCREENSHOTS = P + "compose.recent_screenshots"
    const val DROP_HINT = P + "compose.drop_hint"
    const val PUBLISH = P + "compose.publish"
    const val PUBLISHING = P + "compose.publishing"
    const val PUBLISHED = P + "compose.published"

    const val IMAGE_TOO_MANY = P + "image.too_many"
    const val IMAGE_TOO_LARGE = P + "image.too_large"
    const val IMAGE_UNSUPPORTED = P + "image.unsupported"
    const val IMAGE_TOTAL_TOO_LARGE = P + "image.total_too_large"
    const val COMPOSE_EMPTY = P + "compose.empty"
    const val NO_SCREENSHOTS = P + "compose.no_screenshots"

    /**
     * 失败结果 → 玩家看到的文案：401 / 429 / 连不上用定稿文案，其余直接显示接口给的中文 `message`，没有时用兜底文案。
     */
    fun error(result: ApiResult<*>): UiText = when (result) {
        is ApiResult.NetworkError -> UiText.key(ERROR_NETWORK)
        is ApiResult.Failure -> when {
            result.unauthorized -> UiText.key(ERROR_UNAUTHORIZED)
            result.rateLimited -> UiText.key(ERROR_RATE_LIMITED)
            !result.message.isNullOrBlank() -> UiText.Raw(result.message)
            else -> UiText.key(ERROR_GENERIC)
        }
        is ApiResult.Ok -> UiText.key(ERROR_GENERIC)
    }

    private val DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    /** 相对时间分档：1 分钟内「刚刚」、1 小时内「N 分钟前」、1 天内「N 小时前」、30 天内「N 天前」，再早显示本地日期。 */
    fun relativeTime(createdAt: String, nowMs: Long, zone: ZoneId): UiText {
        val instant = try {
            Instant.parse(createdAt)
        } catch (_: DateTimeParseException) {
            return UiText.Raw(createdAt.take(10))
        }
        val seconds = (nowMs - instant.toEpochMilli()) / 1000
        return when {
            seconds < 60 -> UiText.key(TIME_JUST_NOW)
            seconds < 3600 -> UiText.key(TIME_MINUTES, seconds / 60)
            seconds < 86_400 -> UiText.key(TIME_HOURS, seconds / 3600)
            seconds <= 30 * 86_400L -> UiText.key(TIME_DAYS, seconds / 86_400)
            else -> UiText.Raw(DATE.format(instant.atZone(zone)))
        }
    }
}
