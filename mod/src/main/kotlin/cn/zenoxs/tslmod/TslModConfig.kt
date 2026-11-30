package cn.zenoxs.tslmod

import com.google.gson.GsonBuilder
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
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
) {
    fun save(file: Path) {
        Files.writeString(file, gson.toJson(this) + "\n")
    }

    companion object {
        private val gson = GsonBuilder().setPrettyPrinting().create()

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
            return TslModConfig(version, flag("chatTabsEnabled", defaults.chatTabsEnabled), flag("showUnreadBadge", defaults.showUnreadBadge))
        }
    }
}
