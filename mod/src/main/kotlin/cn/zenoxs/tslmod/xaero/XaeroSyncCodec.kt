package cn.zenoxs.tslmod.xaero

import cn.zenoxs.tslmod.xaero.XaeroJson.bool
import cn.zenoxs.tslmod.xaero.XaeroJson.hasOnly
import cn.zenoxs.tslmod.xaero.XaeroJson.int
import cn.zenoxs.tslmod.xaero.XaeroJson.long
import cn.zenoxs.tslmod.xaero.XaeroJson.string
import com.google.gson.JsonObject
import java.net.URI
import java.net.URISyntaxException

sealed interface XaeroSyncPacket {
    /** 服务端开启同步：所有字段均已通过安全校验，[baseUrl] 不带结尾斜杠。 */
    data class Config(
        val serverId: String,
        val baseUrl: String,
        val defaultRadius: Int,
        /** Minecraft 维度 ID（如 `minecraft:overworld`）→ 静态站维度目录名。 */
        val dimensions: Map<String, String>,
    ) : XaeroSyncPacket

    data object Disabled : XaeroSyncPacket
}

/**
 * `tsl:xaero_sync` v1 的 UTF-8 JSON 编解码。与信标协议同级严格：拒 BOM、拒重复键、拒未知键、`v` 必须为整数 1。
 * `serverId` 与维度目录名只允许 `[a-z0-9_-]{1,32}`，`baseUrl` 只接受 https（或本机调试 http），防止路径穿越与降级。
 */
object XaeroSyncCodec {
    const val CHANNEL = "tsl:xaero_sync"
    const val MAX_OUT = 1024
    const val MAX_IN = 8192
    const val MAX_DIMENSIONS = 32
    private const val MAX_DEPTH = 3
    private const val MAX_URL = 256

    private val safeName = Regex("^[a-z0-9_-]{1,32}$")
    private val dimensionKey = Regex("^[a-z0-9_.-]{1,64}:[a-z0-9_./-]{1,128}$")
    private val safePath = Regex("^[A-Za-z0-9._~/-]*$")
    private val loopbackHosts = setOf("127.0.0.1", "localhost")

    fun validName(name: String) = safeName.matches(name)

    fun hello(modVersion: String, xaeroInstalled: Boolean): ByteArray? {
        if (modVersion.length !in 1..64 || modVersion.isBlank() || modVersion.any(Char::isISOControl)) return null
        if (modVersion.codePoints().anyMatch { it in 0xD800..0xDFFF }) return null
        return JsonObject().apply {
            addProperty("v", 1)
            addProperty("type", "hello")
            addProperty("modVersion", modVersion)
            addProperty("xaeroInstalled", xaeroInstalled)
        }.toString().encodeToByteArray().takeIf { it.size <= MAX_OUT }
    }

    fun decode(bytes: ByteArray): XaeroSyncPacket? {
        val root = XaeroJson.parseObject(bytes, MAX_IN, MAX_DEPTH) ?: return null
        if (root.long("v") != 1L || root.string("type") != "config") return null
        val all = setOf("v", "type", "enabled", "serverId", "baseUrl", "defaultRadius", "dimensions")
        return when (root.bool("enabled")) {
            false -> if (root.hasOnly(setOf("v", "type", "enabled"), all)) XaeroSyncPacket.Disabled else null
            true -> {
                if (!root.hasOnly(all)) return null
                val serverId = root.string("serverId")?.takeIf(::validName) ?: return null
                val baseUrl = root.string("baseUrl")?.let(::normalizeBaseUrl) ?: return null
                val radius = root.int("defaultRadius")?.takeIf { it in 0..XaeroRegionMath.MAX_RADIUS } ?: return null
                val dims = root["dimensions"] as? JsonObject ?: return null
                if (dims.size() > MAX_DIMENSIONS) return null
                val mapping = LinkedHashMap<String, String>()
                for ((key, value) in dims.entrySet()) {
                    if (!dimensionKey.matches(key) || ".." in key) return null
                    mapping[key] = dims.string(key)?.takeIf(::validName) ?: return null
                }
                XaeroSyncPacket.Config(serverId, baseUrl, radius, mapping)
            }
            null -> null
        }
    }

    /** 返回规范化（去结尾 `/`）的地址；不安全或格式不对返回 null。 */
    fun normalizeBaseUrl(raw: String): String? {
        if (raw.length !in 1..MAX_URL || raw.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null
        val uri = try { URI(raw) } catch (_: URISyntaxException) { return null }
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null || uri.isOpaque) return null
        when (scheme) {
            "https" -> {}
            "http" -> if (host !in loopbackHosts) return null
            else -> return null
        }
        val path = uri.rawPath ?: ""
        if (!safePath.matches(path) || path.split('/').any { it == "." || it == ".." }) return null
        val port = if (uri.port == -1) "" else ":${uri.port}"
        return "$scheme://$host$port${path.trimEnd('/')}"
    }

    fun bucketUrl(baseUrl: String, dim: String, bucket: RegionPos): String {
        require(validName(dim))
        return "$baseUrl/$dim/buckets/${bucket.x}_${bucket.z}.json"
    }

    fun regionUrl(baseUrl: String, dim: String, region: RegionPos): String {
        require(validName(dim))
        return "$baseUrl/$dim/regions/${region.x}_${region.z}.zip"
    }
}
