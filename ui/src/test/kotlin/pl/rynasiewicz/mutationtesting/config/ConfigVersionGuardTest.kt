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
    fun `older version is allowed and rewritten as current`() {
        Files.writeString(file, """{"configVersion": 0}""")
        assertEquals(ConfigVersionGuard.Decision.Allowed(ConfigVersionGuard.CURRENT), ConfigVersionGuard.check(file))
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
    fun `current version equals the schema const`() {
        val schema = ConfigJson.read(javaClass.getResource("/schema/mutation-controller.schema.json")!!.readText())
        assertEquals(schema.at("/properties/configVersion/const").asInt(), ConfigVersionGuard.CURRENT)
    }
}
