package cn.zenoxs.tslmod

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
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
            try {
                TslModConfig().also { Files.writeString(file, it.jsonLine(), CREATE_NEW) }
            } catch (_: FileAlreadyExistsException) {
                readExisting(file)
            }
        }

        private fun readExisting(file: Path): TslModConfig = try {
            val root = JsonParser.parseString(Files.readString(file)) as? JsonObject
            val token = root?.get("schemaVersion") as? JsonPrimitive
            val version = if (token?.isNumber == true) token.asString.toIntOrNull() else null
            if (version != null && version > 0) TslModConfig(version) else TslModConfig()
        } catch (_: MalformedInputException) {
            TslModConfig()
        } catch (_: JsonParseException) {
            TslModConfig()
        }
    }
}
