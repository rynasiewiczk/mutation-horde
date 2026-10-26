package pl.rynasiewicz.mutationtesting.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.file.Path

class PluginZipTest {
    @Test
    fun `picks the highest version numerically, not by name`() {
        val names = listOf("dart-mutation-testing-0.2.0.zip", "dart-mutation-testing-0.10.0.zip", "dart-mutation-testing-0.9.1.zip")
        assertEquals("dart-mutation-testing-0.10.0.zip", newestPluginZip(names))
    }

    @Test
    fun `ignores other files`() {
        assertEquals(
            "dart-mutation-testing-0.1.0.zip",
            newestPluginZip(listOf("other-9.0.0.zip", "dart-mutation-testing-0.1.0.zip", "dart-mutation-testing-0.3.0.jar")),
        )
    }

    @Test
    fun `no zip gives null`() {
        assertNull(newestPluginZip(listOf("readme.txt")))
    }

    @Test
    fun `a set path wins over the build folder`() {
        val appRoot = Path.of("app")
        assertEquals(Path.of("C:/x/p.zip"), pluginZipSource("C:/x/p.zip", appRoot))
        assertEquals(appRoot.resolve("tool/mutation/ui/build/distributions"), pluginZipSource(" ", appRoot))
    }
}
