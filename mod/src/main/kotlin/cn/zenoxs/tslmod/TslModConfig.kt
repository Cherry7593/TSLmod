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
            fun flag(key: String, fallback: Boolean): Boolean {
                val token = obj[key] as? JsonPrimitive
                return if (token?.isBoolean == true) token.asBoolean else fallback
            }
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
