package cn.zenoxs.tslmod

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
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
        val config = TslModConfig(2)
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
    fun `parallel first loads create one default config including missing directories`() {
        val nested = directory.resolve("config/tslmod.json")
        val gate = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val readers = List(2) {
                pool.submit(Callable {
                    gate.await(5, TimeUnit.SECONDS)
                    TslModConfig.load(nested)
                })
            }
            readers.forEach { assertEquals(TslModConfig(), it.get(10, TimeUnit.SECONDS)) }
        } finally {
            pool.shutdownNow()
        }
        TslModConfig().save(file)
        assertEquals(Files.readString(file), Files.readString(nested))
    }

    @Test
    fun `invalid UTF-8 uses defaults without changing bytes`() {
        val invalid = byteArrayOf(0xc3.toByte(), 0x28)
        Files.write(file, invalid)
        assertEquals(TslModConfig(), TslModConfig.load(file))
        assertArrayEquals(invalid, Files.readAllBytes(file))
    }

    @Test
    fun `filesystem failures are not mistaken for malformed JSON`() {
        Files.createDirectory(file)
        assertThrows(IOException::class.java) { TslModConfig.load(file) }
        assertTrue(Files.isDirectory(file))
    }

    @Test
    fun `schema version must be a positive Int`() {
        for (token in listOf("0", "-1", "2147483648", "1.5", "true", "null", "\"2\"")) {
            checkFallback("""{"schemaVersion":$token}""")
        }
        val json = """{"schemaVersion":2147483647,"extra":42}"""
        Files.writeString(file, json)
        assertEquals(TslModConfig(Int.MAX_VALUE), TslModConfig.load(file))
        assertEquals(json, Files.readString(file))
    }

    private fun checkFallback(input: String) {
        Files.writeString(file, input)
        assertEquals(TslModConfig(1), TslModConfig.load(file))
        assertEquals(input, Files.readString(file))
    }
}
