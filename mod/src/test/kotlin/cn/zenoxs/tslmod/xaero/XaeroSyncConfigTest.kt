package cn.zenoxs.tslmod.xaero

import cn.zenoxs.tslmod.ChatConfig
import cn.zenoxs.tslmod.TslModConfig
import cn.zenoxs.tslmod.XaeroSyncConfig
import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class XaeroSyncConfigTest {
    @TempDir
    lateinit var dir: Path

    private val file get() = dir.resolve("tslmod.json")

    @Test
    fun `old files without xaero section use defaults and are not rewritten`() {
        val input = """{"schemaVersion":1,"chat":{"tabsEnabled":false}}"""
        Files.writeString(file, input)
        val config = TslModConfig.load(file)
        assertEquals(XaeroSyncConfig(), config.xaero)
        assertEquals(XaeroSyncConfig(enabled = true, radius = 0, mergeMode = "smart", overwriteOlderLocal = true), config.xaero)
        assertEquals(ChatConfig(tabsEnabled = false), config.chat)
        assertEquals(input, Files.readString(file))
    }

    @Test
    fun `xaero settings round trip and keep unknown keys`() {
        Files.writeString(file, """{"schemaVersion":1,"xaero":{"future":"x"},"other":1}""")
        val next = TslModConfig.load(file).let { it.copy(xaero = XaeroSyncConfig(false, 4, "missing_only", false)) }
        next.save(file)
        assertEquals(next, TslModConfig.load(file))
        val json = JsonParser.parseString(Files.readString(file)).asJsonObject
        assertEquals("x", json["xaero"].asJsonObject["future"].asString)
        assertEquals(1, json["other"].asInt)
        assertEquals("missing_only", json["xaero"].asJsonObject["mergeMode"].asString)
    }

    @Test
    fun `invalid fields fall back individually without rewriting`() {
        val input = """{"xaero":{"enabled":"no","radius":7,"mergeMode":"all","overwriteOlderLocal":false}}"""
        Files.writeString(file, input)
        assertEquals(XaeroSyncConfig(overwriteOlderLocal = false), TslModConfig.load(file).xaero)
        assertEquals(input, Files.readString(file))
        for (radius in listOf("-1", "1.5", "\"3\"", "null", "99999999999")) {
            Files.writeString(file, """{"xaero":{"radius":$radius}}""")
            assertEquals(XaeroSyncConfig(), TslModConfig.load(file).xaero, radius)
        }
        Files.writeString(file, """{"xaero":{"radius":6,"enabled":false}}""")
        assertEquals(XaeroSyncConfig(enabled = false, radius = 6), TslModConfig.load(file).xaero)
        Files.writeString(file, """{"xaero":[]}""")
        assertEquals(XaeroSyncConfig(), TslModConfig.load(file).xaero)
    }
}
