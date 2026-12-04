package cn.zenoxs.tslmod

import com.google.gson.GsonBuilder
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonObject
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.charset.MalformedInputException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW

/** Shared configuration; loading an existing file never rewrites it. */
data class TslModConfig(
    val schemaVersion: Int = 1,
    val chatTabsEnabled: Boolean = true,
    val showUnreadBadge: Boolean = true,
    val showClosedHudAlert: Boolean = true,
    val showTimestamps: Boolean = false,
    val ctrlClickCopy: Boolean = true,
) {
    fun save(file: Path) {
        // Re-read at save time so even unknown settings added since startup survive.
        val obj = try {
            val root = JsonParser.parseString(Files.readString(file))
            if (!root.isJsonObject) throw IOException("配置根节点不是 JSON 对象")
            root.asJsonObject
        } catch (_: NoSuchFileException) {
            JsonObject()
        } catch (e: JsonParseException) {
            throw IOException("配置 JSON 无法解析，不覆盖原文件", e)
        }
        gson.toJsonTree(this).asJsonObject.entrySet().forEach { (key, value) -> obj.add(key, value) }
        val temp = Files.createTempFile(file.toAbsolutePath().parent, ".tslmod-", ".tmp")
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

    companion object {
        private val gson = GsonBuilder().serializeNulls().setPrettyPrinting().create()

        fun load(file: Path): TslModConfig {
            val defaults = TslModConfig()
            val text = try {
                Files.readString(file)
            } catch (_: MalformedInputException) {
                return defaults
            } catch (_: NoSuchFileException) {
                try {
                    Files.writeString(file, gson.toJson(defaults) + "\n", CREATE_NEW)
                    return defaults
                } catch (_: FileAlreadyExistsException) {
                    Files.readString(file)
                }
            }
            val root = try {
                JsonParser.parseString(text)
            } catch (_: JsonParseException) {
                return defaults
            }
            if (!root.isJsonObject) return defaults
            val obj = root.asJsonObject
            val version = obj["schemaVersion"]?.let {
                if (!it.isJsonPrimitive || !it.asJsonPrimitive.isNumber) return defaults
                it.asString.toIntOrNull()?.takeIf { n -> n > 0 } ?: return defaults
            } ?: defaults.schemaVersion
            fun flag(key: String, fallback: Boolean) = obj[key]?.takeIf {
                it.isJsonPrimitive && it.asJsonPrimitive.isBoolean
            }?.asBoolean ?: fallback
            return TslModConfig(
                version,
                flag("chatTabsEnabled", defaults.chatTabsEnabled),
                flag("showUnreadBadge", defaults.showUnreadBadge),
                flag("showClosedHudAlert", defaults.showClosedHudAlert),
                flag("showTimestamps", defaults.showTimestamps),
                flag("ctrlClickCopy", defaults.ctrlClickCopy),
            )
        }
    }
}
