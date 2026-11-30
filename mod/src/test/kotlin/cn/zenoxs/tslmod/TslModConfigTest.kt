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

    private fun checkFallback(input: String) {
        Files.writeString(file, input)
        assertEquals(TslModConfig(1), TslModConfig.load(file))
        assertEquals(input, Files.readString(file))
    }
}
