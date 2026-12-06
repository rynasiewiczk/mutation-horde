package pl.rynasiewicz.mutationtesting.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ConfigVersionGuardTest {
    @TempDir
    lateinit var root: Path

    private val file get() = root.resolve(ConfigFiles.COMMITTED)

    @Test
    fun `missing file allows writing the current version`() {
        assertEquals(ConfigVersionGuard.Decision.Allowed(ConfigVersionGuard.CURRENT), ConfigVersionGuard.check(file))
    }

    @Test
    fun `equal version is allowed`() {
        Files.writeString(file, """{"configVersion": ${ConfigVersionGuard.CURRENT}}""")
        assertEquals(ConfigVersionGuard.Decision.Allowed(ConfigVersionGuard.CURRENT), ConfigVersionGuard.check(file))
    }

    @Test
    fun `older version is allowed and flagged as migrated`() {
        Files.writeString(file, """{"configVersion": 1}""")
        assertEquals(ConfigVersionGuard.Decision.Allowed(2, migratedFrom = 1), ConfigVersionGuard.check(file, current = 2))
    }

    @Test
    fun `current version is not flagged as migrated`() {
        Files.writeString(file, """{"configVersion": ${ConfigVersionGuard.CURRENT}}""")
        assertEquals(null, (ConfigVersionGuard.check(file) as ConfigVersionGuard.Decision.Allowed).migratedFrom)
    }

    @Test
    fun `zero or negative configVersion is refused`() {
        for (v in listOf(0, -1)) {
            Files.writeString(file, """{"configVersion": $v}""")
            assertTrue(ConfigVersionGuard.check(file) is ConfigVersionGuard.Decision.Refused, "$v")
        }
    }

    @Test
    fun `a directory at the config path is refused, not thrown`() {
        Files.createDirectory(file)
        assertTrue(ConfigVersionGuard.check(file) is ConfigVersionGuard.Decision.Refused)
    }

    @Test
    fun `invalid UTF-8 is refused, not thrown`() {
        Files.write(file, byteArrayOf('{'.code.toByte(), 0xC3.toByte(), 0x28, '}'.code.toByte()))
        assertTrue(ConfigVersionGuard.check(file) is ConfigVersionGuard.Decision.Refused)
    }

    @Test
    fun `a read failure is refused, not thrown`() {
        Files.writeString(file, """{"configVersion": 1}""")
        val decision = ConfigVersionGuard.check(file, read = { throw java.io.IOException("locked") })
        assertTrue(decision is ConfigVersionGuard.Decision.Refused && decision.message.contains("locked"), "$decision")
    }

    @Test
    fun `newer version is refused naming both versions`() {
        val newer = ConfigVersionGuard.CURRENT + 1
        Files.writeString(file, """{"configVersion": $newer}""")
        val decision = ConfigVersionGuard.check(file)
        assertTrue(decision is ConfigVersionGuard.Decision.Refused, "$decision")
        val message = (decision as ConfigVersionGuard.Decision.Refused).message
        assertTrue(message.contains("$newer") && message.contains("${ConfigVersionGuard.CURRENT}"), message)
    }

    @Test
    fun `malformed file is refused and left untouched`() {
        val text = """{"configVersion": 1,"""
        Files.writeString(file, text)
        val decision = ConfigVersionGuard.check(file)
        assertTrue(decision is ConfigVersionGuard.Decision.Refused, "$decision")
        assertEquals(text, Files.readString(file))
    }

    @Test
    fun `non-integer or missing configVersion is refused`() {
        for (text in listOf("""{"configVersion": "1"}""", """{}""", """[]""")) {
            Files.writeString(file, text)
            assertTrue(ConfigVersionGuard.check(file) is ConfigVersionGuard.Decision.Refused, text)
        }
    }

    @Test
    fun `current version is the newest version the schema accepts`() {
        val schema = ConfigJson.read(javaClass.getResource("/schema/mutation-controller.schema.json")!!.readText())
        assertEquals(schema.at("/properties/configVersion/enum").maxOf { it.asInt() }, ConfigVersionGuard.CURRENT)
        assertEquals(2, ConfigVersionGuard.CURRENT)
    }

    @Test
    fun `a version 1 file is migrated to the current version`() {
        Files.writeString(file, """{"configVersion": 1}""")
        assertEquals(ConfigVersionGuard.Decision.Allowed(ConfigVersionGuard.CURRENT, migratedFrom = 1), ConfigVersionGuard.check(file))
    }

    @Test
    fun `the schema accepts every version up to the current one and no newer`() {
        val schema = ConfigJson.read(javaClass.getResource("/schema/mutation-controller.schema.json")!!.readText())
        assertEquals((1..ConfigVersionGuard.CURRENT).toList(), schema.at("/properties/configVersion/enum").map { it.asInt() })
    }
}
