package pl.rynasiewicz.mutationtesting.release

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText

class PluginVersionTest {
    @Test
    fun `plain SemVer, prerelease and dev versions parse and print back`() {
        for (text in listOf("1.0.0", "1.1.0-beta.2", "1.0.0-dev.abc1234")) {
            assertEquals(text, PluginVersion.parse(text).toString())
        }
        assertEquals(PluginVersion(1, 1, 0, "beta.2"), PluginVersion.parse("1.1.0-beta.2"))
    }

    @Test
    fun `the old build suffix is a parse error naming the removed scheme`() {
        val e = assertThrows<IllegalArgumentException> { PluginVersion.parse("0.12.8+0") }
        assertTrue(e.message!!.contains("+w"), e.message)
    }

    @Test
    fun `other malformed versions are rejected`() {
        for (bad in listOf("", "1.0", "a.b.c", "1.0.0 ", "1.0.0-", "v1.0.0")) {
            assertThrows<IllegalArgumentException>(bad) { PluginVersion.parse(bad) }
        }
    }

    @Test
    fun `a local build is the base version with a dev suffix`() {
        assertEquals("1.0.0-dev.abc1234", PluginVersion.parse("1.0.0").dev("abc1234").toString())
    }

    @Test
    fun `a stable tag yields the release version on the stable channel`() {
        val r = ReleaseTag.parse("v1.0.0")
        assertEquals("1.0.0", r.version.toString())
        assertNull(r.channel)
    }

    @Test
    fun `a beta tag selects the beta channel`() {
        val r = ReleaseTag.parse("v1.0.0-beta.1")
        assertEquals("1.0.0-beta.1", r.version.toString())
        assertEquals("beta", r.channel)
    }

    @Test
    fun `a tag without v or a dev tag is refused`() {
        assertThrows<IllegalArgumentException> { ReleaseTag.parse("1.0.0") }
        assertThrows<IllegalArgumentException> { ReleaseTag.parse("v1.0.0-dev.abc1234") }
    }

    @Test
    fun `only numbered beta tags are pre-releases, any other suffix is refused`() {
        assertThrows<IllegalArgumentException> { ReleaseTag.parse("v1.0.0-rc.1") }
        assertThrows<IllegalArgumentException> { ReleaseTag.parse("v1.0.0-beta") }
        assertThrows<IllegalArgumentException> { ReleaseTag.parse("v1.0.0-beta.x") }
        assertEquals("1.1.0-beta.12", ReleaseTag.parse("v1.1.0-beta.12").version.toString())
    }

    @Test
    fun `the version logic has no Swing or platform import`() {
        val dir = Path.of("src/main/kotlin/pl/rynasiewicz/mutationtesting/release")
        Files.list(dir).use { it.toList() }.forEach {
            assertTrue(!it.readText().contains(Regex("""import (javax.swing|java.awt|com.intellij)""")), it.toString())
        }
    }

    @Test
    fun `a local buildPlugin never writes the version file`() {
        val build = Path.of("../ui/build.gradle.kts").readText()
        assertTrue(!build.contains("writeText") && !build.contains("bump"), "ui/build.gradle.kts must not write the version")
        assertTrue(Path.of("../ui/gradle.properties").readText().contains(Regex("""(?m)^pluginVersion=\d+\.\d+\.\d+\r?$""")))
    }
}
