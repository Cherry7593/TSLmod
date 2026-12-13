package cn.zenoxs.tslmod.community

import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest

/**
 * 模组令牌的本地存放：单独一个文件（默认 `config/tslmod/community-token`），只存令牌本身，不进 `tslmod.json`。
 * POSIX 系统上文件权限为 `rw-------`；先写同目录临时文件再原子替换，写到一半崩溃也不会留下半截令牌。
 */
class TokenStore(val file: Path) {
    /** 读取令牌；文件不存在、读不了或内容不像令牌时返回 null（不删除、不改写）。 */
    fun read(): Secret? = try {
        Files.readString(file).trim().takeIf(TOKEN::matches)?.let(::Secret)
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    @Throws(IOException::class)
    fun write(token: Secret) {
        require(TOKEN.matches(token.value)) { "令牌格式不正确" }
        val dir = file.toAbsolutePath().parent
        Files.createDirectories(dir)
        val posix = dir.fileSystem.supportedFileAttributeViews().contains("posix")
        val temp = if (posix) {
            Files.createTempFile(dir, ".community-token-", ".tmp", PosixFilePermissions.asFileAttribute(OWNER_ONLY))
        } else {
            Files.createTempFile(dir, ".community-token-", ".tmp")
        }
        try {
            Files.writeString(temp, token.value)
            try {
                Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, file, REPLACE_EXISTING)
            }
            if (posix) Files.setPosixFilePermissions(file, OWNER_ONLY)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    fun exists(): Boolean = Files.exists(file)

    /** 删除本地令牌；返回删除前是否存在。 */
    @Throws(IOException::class)
    fun delete(): Boolean = Files.deleteIfExists(file)

    companion object {
        const val DEFAULT_FILE = "community-token"

        /**
         * 令牌按签发它的站点分文件：默认官网用 [DEFAULT_FILE]，其他地址（本地联调）各用一个带地址摘要的文件，
         * 改了 `baseUrl` 不会把官网令牌发给别的站点。
         */
        fun fileNameFor(baseUrl: String, defaultBaseUrl: String): String {
            val origin = canonical(baseUrl)
            if (origin == canonical(defaultBaseUrl)) return DEFAULT_FILE
            val digest = MessageDigest.getInstance("SHA-256").digest(origin.toByteArray(Charsets.UTF_8))
            return DEFAULT_FILE + "-" + digest.take(6).joinToString("") { "%02x".format(it) }
        }

        /** 只把 scheme 与主机名转小写，路径大小写保留（同主机不同大小写的路径可能是不同应用）。 */
        private fun canonical(url: String): String {
            val text = url.trim().trimEnd('/')
            val uri = try { URI(text) } catch (_: URISyntaxException) { return text }
            val scheme = uri.scheme?.lowercase() ?: return text
            val host = uri.host?.lowercase() ?: return text
            val port = if (uri.port >= 0) ":${uri.port}" else ""
            return "$scheme://$host$port${uri.rawPath.orEmpty()}"
        }

        /** 契约 2.4：`tslmod_` 加 base64url；服务端只接受总长 ≤ 128。 */
        val TOKEN = Regex("^tslmod_[A-Za-z0-9_-]{16,121}$")
        private val OWNER_ONLY = PosixFilePermissions.fromString("rw-------")
    }
}
