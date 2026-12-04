package cn.zenoxs.tslmod

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class TslModConfigTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("tslmod.json")

    @Test
    fun `missing file gets default configuration`() {
        assertEquals(TslModConfig(1), TslModConfig.load(file))
        assertTrue(Files.isRegularFile(file))
        assertEquals(1, com.google.gson.JsonParser.parseString(Files.readString(file)).asJsonObject["schemaVersion"].asInt)
    }

    @Test
    fun `saved configuration can be read back`() {
        val config = TslModConfig(2, chatTabsEnabled = false, showUnreadBadge = false)
        config.save(file)
        assertEquals(config, TslModConfig.load(file))
    }

    @Test
    fun `missing field uses default without rewriting file`() {
        checkFallback("""{"other": true}""")
    }

    @Test
    fun `corrupt or mistyped configuration is preserved`() {
        for (input in listOf("{", "null", "[]", """{"schemaVersion":"bad"}""")) {
            checkFallback(input)
        }
    }

    @Test
    fun `legacy config enables both flags without rewriting`() {
        val input = """{"schemaVersion":2}"""
        Files.writeString(file, input)
        assertEquals(TslModConfig(2, true, true), TslModConfig.load(file))
        assertEquals(input, Files.readString(file))
    }

    @Test
    fun `flags are independent and must be booleans`() {
        Files.writeString(file, """{"chatTabsEnabled":false,"showUnreadBadge":"false"}""")
        assertEquals(TslModConfig(1, false, true), TslModConfig.load(file))
    }

    @Test
    fun `changing settings preserves nested unknown keys and legacy schema`() {
        val extra = """{"array":[false,3,null],"text":"未知","empty":null}"""
        Files.writeString(file, """{"schemaVersion":7,"other":$extra,"chatTabsEnabled":false,"showUnreadBadge":false}""")
        val old = TslModConfig.load(file)
        assertEquals(TslModConfig(7, false, false, true, false, true), old)
        val next = old.copy(showClosedHudAlert = false, showTimestamps = true, ctrlClickCopy = false)
        next.save(file)
        assertEquals(next, TslModConfig.load(file))
        val json = com.google.gson.JsonParser.parseString(Files.readString(file)).asJsonObject
        assertEquals(com.google.gson.JsonParser.parseString(extra), json["other"])
    }

    @Test
    fun `mistyped new flags use their individual defaults`() {
        Files.writeString(file, """{"showClosedHudAlert":null,"showTimestamps":1,"ctrlClickCopy":"false"}""")
        assertEquals(TslModConfig(), TslModConfig.load(file))
    }

    @Test
    fun `cannot overwrite a damaged file from settings`() {
        for (bad in listOf("{", "null", "[]")) {
            Files.writeString(file, bad)
            org.junit.jupiter.api.assertThrows<java.io.IOException> { TslModConfig().save(file) }
            assertEquals(bad, Files.readString(file))
        }
    }

    private fun checkFallback(input: String) {
        Files.writeString(file, input)
        assertEquals(TslModConfig(1), TslModConfig.load(file))
        assertEquals(input, Files.readString(file))
    }
}
