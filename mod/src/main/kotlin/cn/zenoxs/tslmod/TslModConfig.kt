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
data class TslModConfig(val schemaVersion: Int = 1) {
    fun save(file: Path) {
        Files.writeString(file, jsonLine())
    }

    private fun jsonLine() = gson.toJson(this) + "\n"

    companion object {
        private val gson = GsonBuilder().setPrettyPrinting().create()

        fun load(file: Path): TslModConfig = try {
            readExisting(file)
        } catch (_: NoSuchFileException) {
            file.parent?.let { Files.createDirectories(it) }
            val defaults = TslModConfig()
            try {
                Files.writeString(file, defaults.jsonLine(), CREATE_NEW)
                defaults
            } catch (_: FileAlreadyExistsException) {
                readExisting(file)
            }
        }

        private fun readExisting(file: Path): TslModConfig {
            val defaults = TslModConfig()
            val root = try {
                JsonParser.parseString(Files.readString(file))
            } catch (_: MalformedInputException) {
                return defaults
            } catch (_: JsonParseException) {
                return defaults
            }
            if (!root.isJsonObject) return defaults
            val version = root.asJsonObject["schemaVersion"] ?: return defaults
            if (!version.isJsonPrimitive || !version.asJsonPrimitive.isNumber) return defaults
            return version.asString.toIntOrNull()?.takeIf { it > 0 }?.let(::TslModConfig) ?: defaults
        }
    }
}
