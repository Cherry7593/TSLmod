package cn.zenoxs.tslmod

import cn.zenoxs.tslmod.client.TslModClient
import com.google.gson.JsonParser
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir

class TslModConfigTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("tslmod.json")

    @Test
    fun `saved configuration can be read back`() {
        val config = TslModConfig(2, ChatConfig(tabsEnabled = false, showUnreadBadge = false))
        config.save(file)
        assertEquals(config, TslModConfig.load(file))
    }

    @Test
    fun `invalid documents and schema versions are preserved`() {
        val versions = listOf("0", "-1", "2147483648", "1.5", "1e1", "true", "null", "[]", "{}", "\"2\"")
        val documents = listOf("", "{", "null", "[]", """{"other":true}""", """{"schemaVersion":"bad"}""")
        for (input in documents + versions.map { """{"schemaVersion":$it}""" }) {
            Files.writeString(file, input)
            assertEquals(TslModConfig(), TslModConfig.load(file))
            assertEquals(input, Files.readString(file))
        }
    }

    @Test
    fun `legacy config enables both flags without rewriting`() {
        val input = """{"schemaVersion":2}"""
        Files.writeString(file, input)
        assertEquals(TslModConfig(2, ChatConfig(tabsEnabled = true, showUnreadBadge = true)), TslModConfig.load(file))
        assertEquals(input, Files.readString(file))
    }

    @Test
    fun `legacy flat flags are independent and must be booleans`() {
        Files.writeString(file, """{"chatTabsEnabled":false,"showUnreadBadge":"false"}""")
        assertEquals(TslModConfig(1, ChatConfig(tabsEnabled = false, showUnreadBadge = true)), TslModConfig.load(file))
    }

    @Test
    fun `nested chat flags override legacy flat keys and mistyped nested falls back to legacy`() {
        Files.writeString(
            file,
            """{"chatTabsEnabled":false,"showTimestamps":true,"chat":{"tabsEnabled":true,"showTimestamps":"bad","ctrlClickCopy":false}}""",
        )
        assertEquals(
            TslModConfig(
                schemaVersion = 1,
                chat = ChatConfig(tabsEnabled = true, showTimestamps = true, ctrlClickCopy = false),
            ),
            TslModConfig.load(file),
        )
    }

    @Test
    fun `changing settings migrates legacy flat keys while preserving unknown keys and legacy schema`() {
        val extra = """{"array":[false,3,null],"text":"未知","empty":null}"""
        Files.writeString(
            file,
            """{"schemaVersion":7,"other":$extra,"chat":{"futureFlag":123},"chatTabsEnabled":false,"showUnreadBadge":false}""",
        )
        val old = TslModConfig.load(file)
        assertEquals(
            TslModConfig(7, ChatConfig(tabsEnabled = false, showUnreadBadge = false, showClosedHudAlert = true, showTimestamps = false, ctrlClickCopy = true)),
            old,
        )
        val next = old.copy(chat = old.chat.copy(showClosedHudAlert = false, showTimestamps = true, ctrlClickCopy = false))
        next.save(file)
        assertEquals(next, TslModConfig.load(file))
        val json = JsonParser.parseString(Files.readString(file)).asJsonObject
        assertEquals(JsonParser.parseString(extra), json["other"])
        assertEquals(123, json["chat"].asJsonObject["futureFlag"].asInt)
        assertFalse(json.has("chatTabsEnabled"))
        assertFalse(json.has("showUnreadBadge"))
    }

    @Test
    fun `HUD follow and PM badge flags default on for old files and round-trip independently`() {
        val input = """{"schemaVersion":1,"chat":{"tabsEnabled":true,"showUnreadBadge":false,"futureFlag":"x"}}"""
        Files.writeString(file, input)
        val old = TslModConfig.load(file)
        assertEquals(ChatConfig(showUnreadBadge = false, hudFollowsTab = true, showPmUnreadBadge = true), old.chat)
        assertEquals(input, Files.readString(file)) // 读取不自动改写

        val next = old.copy(chat = old.chat.copy(hudFollowsTab = false, showPmUnreadBadge = false))
        next.save(file)
        assertEquals(next, TslModConfig.load(file))
        val chat = JsonParser.parseString(Files.readString(file)).asJsonObject["chat"].asJsonObject
        assertFalse(chat["hudFollowsTab"].asBoolean); assertFalse(chat["showPmUnreadBadge"].asBoolean)
        assertFalse(chat["showUnreadBadge"].asBoolean); assertEquals("x", chat["futureFlag"].asString)

        // 新键没有旧版平铺写法：顶层同名键不生效，类型不对回落默认。
        Files.writeString(file, """{"hudFollowsTab":false,"showPmUnreadBadge":false,"chat":{"hudFollowsTab":"no","showPmUnreadBadge":0}}""")
        assertEquals(TslModConfig(), TslModConfig.load(file))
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
            assertThrows(IOException::class.java) { TslModConfig().save(file) }
            assertEquals(bad, Files.readString(file))
        }
    }

    @Test
    fun `parallel first loads create one default config including missing directories`() {
        val nested = directory.resolve("config/tslmod.json")
        val gate = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val readers = List(2) {
                pool.submit<TslModConfig> {
                    gate.await(5, TimeUnit.SECONDS)
                    TslModConfig.load(nested)
                }
            }
            readers.forEach { assertEquals(TslModConfig(), it.get(10, TimeUnit.SECONDS)) }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(TslModConfig(), TslModConfig.load(nested))
        assertTrue(Files.readString(nested).contains("\"schemaVersion\": 1"))
    }

    @EnabledOnOs(OS.LINUX, OS.MAC)
    @Test
    fun `first load retries a claimed path without replacing it`() {
        // 悬空链接保证首次读报缺失、CREATE_NEW 报已存在、重读仍报缺失，无需赌线程时序。
        Files.createSymbolicLink(file, directory.resolve("absent"))
        assertThrows(NoSuchFileException::class.java) { TslModConfig.load(file) }
        assertTrue(Files.isSymbolicLink(file))
    }

    @Test
    fun `client initialization resets previously loaded config on IO failure`() {
        TslModConfig(7).save(file)
        TslModClient.loadConfig(file)
        assertEquals(TslModConfig(7), TslModClient.config)
        assertThrows(IOException::class.java) { TslModConfig.load(directory) }
        TslModClient.loadConfig(directory)
        assertEquals(TslModConfig(), TslModClient.config)
        assertTrue(Files.isDirectory(directory))
    }

    @Test
    fun `invalid UTF-8 uses defaults without changing bytes`() {
        val invalid = byteArrayOf(0xc3.toByte(), 0x28)
        Files.write(file, invalid)
        assertEquals(TslModConfig(), TslModConfig.load(file))
        assertArrayEquals(invalid, Files.readAllBytes(file))
    }

    @Test
    fun `maximum schema version and unknown fields survive load`() {
        val json = """{"schemaVersion":2147483647,"extra":42}"""
        Files.writeString(file, json)
        assertEquals(TslModConfig(Int.MAX_VALUE), TslModConfig.load(file))
        assertEquals(json, Files.readString(file))
    }
}
