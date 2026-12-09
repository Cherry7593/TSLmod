package cn.zenoxs.tslmod

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.io.IOException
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

/** Shared configuration grouped by module; loading an existing file never rewrites it. */
data class TslModConfig(
    val schemaVersion: Int = 1,
    val chat: ChatConfig = ChatConfig(),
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
    }
}
