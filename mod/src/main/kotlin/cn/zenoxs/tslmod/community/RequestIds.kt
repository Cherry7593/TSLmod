package cn.zenoxs.tslmod.community

import java.security.SecureRandom

/** 发评论 / 发帖的幂等编号：8–64 位 `[A-Za-z0-9_-]`。 */
object RequestIds {
    val PATTERN = Regex("^[A-Za-z0-9_-]{8,64}$")
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-"
    private val random = SecureRandom()

    /** `<prefix>-` 加 22 位随机字符（约 132 位熵）。[prefix] 只能是字母数字，例如 `c`（评论）、`p`（发帖）。 */
    fun generate(prefix: String): String {
        require(prefix.matches(Regex("[A-Za-z0-9]{1,8}"))) { "requestId 前缀不合法" }
        val body = CharArray(22) { ALPHABET[random.nextInt(ALPHABET.length)] }
        return "$prefix-${String(body)}"
    }
}

/**
 * 同一份内容的重发复用同一个 requestId（网络超时后再点一次不会重复发出），内容变了或已经发成功就换新的。
 * [fingerprint] 用内容本身（正文、回复对象、图片列表）比较。
 */
class SubmitKey(private val newId: () -> String) {
    private var fingerprint: Any? = null
    private var id: String? = null

    fun idFor(fingerprint: Any): String {
        val current = id
        if (current != null && this.fingerprint == fingerprint) return current
        return newId().also { this.fingerprint = fingerprint; id = it }
    }

    /** 已经成功（或服务端明确拒绝）：下一次提交用新编号。 */
    fun settle() {
        fingerprint = null
        id = null
    }
}
