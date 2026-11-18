import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Files

class PluginVersionTest {
    @Test
    fun `parses and prints x y z plus w`() {
        val v = PluginVersion.parse("0.4.1+0")
        assertEquals(PluginVersion(0, 4, 1, 0), v)
        assertEquals("0.4.1+0", v.toString())
    }

    @Test
    fun `bumping increments only the patch part`() {
        assertEquals("2.7.10+5", PluginVersion.parse("2.7.9+5").bumpPatch().toString())
    }

    @Test
    fun `malformed version names the expected format`() {
        for (bad in listOf("0.4.1", "0.4+1", "a.b.c+d", "0.4.1+0 ", "")) {
            val e = assertThrows<IllegalArgumentException> { PluginVersion.parse(bad) }
            assertTrue(e.message!!.contains("x.y.z+w"), e.message)
        }
    }

    @Test
    fun `bumpInFile rewrites only the pluginVersion line and keeps hand edits`() {
        val file = Files.createTempFile("gradle", ".properties").toFile()
        file.writeText("org.gradle.jvmargs=-Xmx2g\npluginVersion=1.3.0+7\nother=x\n")
        assertEquals("1.3.1+7", PluginVersion.bumpInFile(file).toString())
        assertEquals("org.gradle.jvmargs=-Xmx2g\npluginVersion=1.3.1+7\nother=x\n", file.readText())
        // a hand edit of x/y/w between builds survives the next bump
        file.writeText(file.readText().replace("1.3.1+7", "2.0.0+9"))
        assertEquals("2.0.1+9", PluginVersion.bumpInFile(file).toString())
    }

    @Test
    fun `readFromFile does not change the file`() {
        val file = Files.createTempFile("gradle", ".properties").toFile()
        file.writeText("pluginVersion=0.4.1+0\n")
        assertEquals("0.4.1+0", PluginVersion.readFromFile(file).toString())
        assertEquals("pluginVersion=0.4.1+0\n", file.readText())
    }
}
