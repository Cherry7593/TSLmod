package cn.zenoxs.tslmod

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.nio.charset.MalformedInputException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW

data class ChatConfig(
    val tabsEnabled: Boolean = true,
    /** 合上聊天框时左下角也显示当前选中的频道（选“综合”时仍是原版）。 */
    val hudFollowsTab: Boolean = true,
    /** 普通频道页签上的未读红点；键名沿用旧版“未读红点”。 */
    val showUnreadBadge: Boolean = true,
    /** 私聊页签与私聊联系人列表里的未读红点。 */
    val showPmUnreadBadge: Boolean = true,
    val showClosedHudAlert: Boolean = true,
    val showTimestamps: Boolean = false,
    val ctrlClickCopy: Boolean = true,
)

/** Xaero 世界地图同步（`tsl:xaero_sync`）的玩家侧设置。 */
data class XaeroSyncConfig(
    val enabled: Boolean = true,
    /** 0 表示跟随服务端默认（当前默认 2 = 5x5 区域），1..6 可由玩家自定义。 */
    val radius: Int = 0,
    /** `smart` | `missing_only`。 */
    val mergeMode: String = "smart",
    val overwriteOlderLocal: Boolean = true,
) {
    companion object {
        const val MAX_RADIUS = 6
        val MERGE_MODES = setOf("smart", "missing_only")
    }
}

/** 游戏内 TSL 社区。登录令牌不在这里，单独存在 `config/tslmod/community-token`。 */
data class CommunityConfig(
    /** 官网地址（不带末尾 `/`）；本地预览测试时可改成 `http://localhost:3000` 之类。 */
    val baseUrl: String = DEFAULT_BASE_URL,
    /** 聊天等文本里点社区帖子链接时直接在游戏里打开详情；关掉则完全走原版打开网址流程。 */
    val openLinksInGame: Boolean = true,
) {
    companion object {
        const val DEFAULT_BASE_URL = "https://zenoxs.cn"

        private val LOOPBACK = setOf("localhost", "127.0.0.1", "[::1]")

        /**
         * 只接受带主机名、无查询串与账号信息的 https 地址；明文 http 只允许本机回环（联调用），
         * 免得令牌在网络上明文传输。去掉末尾 `/`；不合法时返回 null。
         */
        fun normalizeBaseUrl(raw: String): String? {
            val text = raw.trim().trimEnd('/')
            val uri = try { URI(text) } catch (_: URISyntaxException) { return null }
            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.lowercase()
            if (host.isNullOrEmpty() || uri.rawQuery != null || uri.rawFragment != null || uri.rawUserInfo != null) return null
            if (scheme != "https" && !(scheme == "http" && host in LOOPBACK)) return null
            return text
        }
    }
}

/** Shared configuration grouped by module; loading an existing file never rewrites it. */
data class TslModConfig(
    val schemaVersion: Int = 1,
    val chat: ChatConfig = ChatConfig(),
    val xaero: XaeroSyncConfig = XaeroSyncConfig(),
    val community: CommunityConfig = CommunityConfig(),
) {
    fun save(file: Path) {
        // Re-read at save time so unknown keys at top level or inside module sections survive.
        val obj = try {
            val root = JsonParser.parseString(Files.readString(file))
            if (!root.isJsonObject) throw IOException("配置根节点不是 JSON 对象")
            root.asJsonObject
        } catch (_: NoSuchFileException) {
            JsonObject()
        } catch (e: JsonParseException) {
            throw IOException("配置 JSON 无法解析，不覆盖原文件", e)
        }

        obj.addProperty("schemaVersion", schemaVersion)
        val chatObj = (obj["chat"] as? JsonObject) ?: JsonObject()
        gson.toJsonTree(chat).asJsonObject.entrySet().forEach { (key, value) -> chatObj.add(key, value) }
        obj.add("chat", chatObj)
        LEGACY_CHAT_KEYS.forEach(obj::remove)
        val xaeroObj = (obj["xaero"] as? JsonObject) ?: JsonObject()
        gson.toJsonTree(xaero).asJsonObject.entrySet().forEach { (key, value) -> xaeroObj.add(key, value) }
        obj.add("xaero", xaeroObj)
        val communityObj = (obj["community"] as? JsonObject) ?: JsonObject()
        gson.toJsonTree(community).asJsonObject.entrySet().forEach { (key, value) -> communityObj.add(key, value) }
        obj.add("community", communityObj)

        val parent = file.toAbsolutePath().parent
        Files.createDirectories(parent)
        val temp = Files.createTempFile(parent, ".tslmod-", ".tmp")
        try {
            Files.writeString(temp, gson.toJson(obj) + "\n")
            try {
                Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, file, REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun jsonLine() = gson.toJson(this) + "\n"

    companion object {
        private val gson = GsonBuilder().serializeNulls().setPrettyPrinting().create()
        private val LEGACY_CHAT_KEYS = listOf(
            "chatTabsEnabled",
            "showUnreadBadge",
            "showClosedHudAlert",
            "showTimestamps",
            "ctrlClickCopy",
        )

        fun load(file: Path): TslModConfig = try {
            readExisting(file)
        } catch (_: NoSuchFileException) {
            file.parent?.let { Files.createDirectories(it) }
            try {
                TslModConfig().also { Files.writeString(file, it.jsonLine(), CREATE_NEW) }
            } catch (_: FileAlreadyExistsException) {
                readExisting(file)
            }
        }

        private fun readExisting(file: Path): TslModConfig {
            val defaults = TslModConfig()
            val obj = try {
                JsonParser.parseString(Files.readString(file)) as? JsonObject ?: return defaults
            } catch (_: MalformedInputException) {
                return defaults
            } catch (_: JsonParseException) {
                return defaults
            }
            val version = if (obj.has("schemaVersion")) {
                val token = obj["schemaVersion"] as? JsonPrimitive
                val parsed = if (token?.isNumber == true) token.asString.toIntOrNull() else null
                if (parsed == null || parsed <= 0) return defaults
                parsed
            } else {
                defaults.schemaVersion
            }

            val chatObj = obj["chat"] as? JsonObject
            fun chatFlag(nestedKey: String, legacyKey: String?, fallback: Boolean): Boolean {
                val nested = chatObj?.get(nestedKey) as? JsonPrimitive
                if (nested?.isBoolean == true) return nested.asBoolean
                val legacy = legacyKey?.let { obj[it] as? JsonPrimitive }
                return if (legacy?.isBoolean == true) legacy.asBoolean else fallback
            }

            val chatDefaults = defaults.chat
            return TslModConfig(
                xaero = readXaero(obj["xaero"] as? JsonObject, defaults.xaero),
                community = readCommunity(obj["community"] as? JsonObject, defaults.community),
                schemaVersion = version,
                chat = ChatConfig(
                    tabsEnabled = chatFlag("tabsEnabled", "chatTabsEnabled", chatDefaults.tabsEnabled),
                    // 新键没有旧版平铺写法：缺失或类型不对时用默认值。
                    hudFollowsTab = chatFlag("hudFollowsTab", null, chatDefaults.hudFollowsTab),
                    showUnreadBadge = chatFlag("showUnreadBadge", "showUnreadBadge", chatDefaults.showUnreadBadge),
                    showPmUnreadBadge = chatFlag("showPmUnreadBadge", null, chatDefaults.showPmUnreadBadge),
                    showClosedHudAlert = chatFlag("showClosedHudAlert", "showClosedHudAlert", chatDefaults.showClosedHudAlert),
                    showTimestamps = chatFlag("showTimestamps", "showTimestamps", chatDefaults.showTimestamps),
                    ctrlClickCopy = chatFlag("ctrlClickCopy", "ctrlClickCopy", chatDefaults.ctrlClickCopy),
                ),
            )
        }

        /** 每个字段独立回退：地址缺失、类型不对或不合法时用默认官网；开关缺失或不是布尔值时默认开。 */
        private fun readCommunity(obj: JsonObject?, defaults: CommunityConfig): CommunityConfig {
            if (obj == null) return defaults
            val baseUrl = (obj["baseUrl"] as? JsonPrimitive)?.takeIf { it.isString }?.asString
                ?.let(CommunityConfig::normalizeBaseUrl) ?: defaults.baseUrl
            val openLinks = (obj["openLinksInGame"] as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean ?: defaults.openLinksInGame
            return CommunityConfig(baseUrl, openLinks)
        }

        /** 每个字段独立回退默认值：缺失、类型错误或越界都不影响其他字段。 */
        private fun readXaero(obj: JsonObject?, defaults: XaeroSyncConfig): XaeroSyncConfig {
            if (obj == null) return defaults
            fun prim(key: String) = obj[key] as? JsonPrimitive
            val enabled = prim("enabled")?.takeIf { it.isBoolean }?.asBoolean ?: defaults.enabled
            val radius = prim("radius")?.takeIf { it.isNumber }?.asString?.toIntOrNull()
                ?.takeIf { it in 0..XaeroSyncConfig.MAX_RADIUS } ?: defaults.radius
            val mode = prim("mergeMode")?.takeIf { it.isString }?.asString
                ?.takeIf { it in XaeroSyncConfig.MERGE_MODES } ?: defaults.mergeMode
            val overwrite = prim("overwriteOlderLocal")?.takeIf { it.isBoolean }?.asBoolean ?: defaults.overwriteOlderLocal
            return XaeroSyncConfig(enabled, radius, mode, overwrite)
        }
    }
}
