package cn.zenoxs.tslmod.community

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom

/**
 * `multipart/form-data` 请求体（RFC 7578）。文件段只记路径与大小，发送时由调用方按段流式读取，
 * 不把整批原图读进内存；[toByteArray] 只给测试和小请求用。
 */
class MultipartBody private constructor(val boundary: String, val segments: List<Segment>) {
    sealed interface Segment {
        val length: Long

        class Bytes(val bytes: ByteArray) : Segment {
            override val length get() = bytes.size.toLong()
        }

        class File(val path: Path, override val length: Long) : Segment
    }

    val contentType get() = "multipart/form-data; boundary=$boundary"
    val contentLength get() = segments.sumOf { it.length }

    fun toByteArray(): ByteArray {
        val out = ByteArrayOutputStream()
        for (segment in segments) when (segment) {
            is Segment.Bytes -> out.write(segment.bytes)
            is Segment.File -> out.write(Files.readAllBytes(segment.path))
        }
        return out.toByteArray()
    }

    class Builder(private val boundary: String = randomBoundary()) {
        private val segments = ArrayList<Segment>()

        init {
            require(boundary.matches(Regex("[A-Za-z0-9'()+_,./:=?-]{1,70}"))) { "boundary 不合法" }
        }

        fun text(name: String, value: String) = apply {
            head("Content-Disposition: form-data; name=\"${quote(name)}\"\r\n\r\n")
            segments += Segment.Bytes(value.toByteArray(Charsets.UTF_8))
            segments += Segment.Bytes(CRLF)
        }

        fun file(name: String, filename: String, contentType: String, path: Path, size: Long) = apply {
            fileHead(name, filename, contentType)
            segments += Segment.File(path, size)
            segments += Segment.Bytes(CRLF)
        }

        fun file(name: String, filename: String, contentType: String, bytes: ByteArray) = apply {
            fileHead(name, filename, contentType)
            segments += Segment.Bytes(bytes)
            segments += Segment.Bytes(CRLF)
        }

        fun build(): MultipartBody {
            val all = ArrayList(segments)
            all += Segment.Bytes("--$boundary--\r\n".toByteArray(Charsets.US_ASCII))
            return MultipartBody(boundary, all)
        }

        private fun fileHead(name: String, filename: String, contentType: String) = head(
            "Content-Disposition: form-data; name=\"${quote(name)}\"; filename=\"${quote(filename)}\"\r\n" +
                "Content-Type: ${contentType.filter { it.code in 0x20..0x7e }}\r\n\r\n",
        )

        private fun head(headers: String) {
            segments += Segment.Bytes("--$boundary\r\n$headers".toByteArray(Charsets.UTF_8))
        }
    }

    companion object {
        private val CRLF = "\r\n".toByteArray(Charsets.US_ASCII)
        private val random = SecureRandom()

        fun randomBoundary(): String {
            val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
            return "----TSLmodBoundary" + String(CharArray(24) { chars[random.nextInt(chars.length)] })
        }

        /** 引号内的字段名 / 文件名：去掉换行等控制字符，`"` 与 `\` 按 WHATWG 规则转义为百分号形式。 */
        fun quote(value: String): String = buildString {
            for (ch in value) when {
                ch == '"' -> append("%22")
                ch == '\\' -> append("%5C")
                ch.code < 0x20 || ch.code == 0x7f -> {}
                else -> append(ch)
            }
        }
    }
}
