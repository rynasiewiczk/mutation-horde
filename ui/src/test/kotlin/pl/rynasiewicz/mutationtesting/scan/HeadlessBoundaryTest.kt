package pl.rynasiewicz.mutationtesting.scan

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * The headless packages import nothing from the IntelliJ Platform, so they can move to a core
 * module with no IDE on its classpath (ADR 0029). This is the text scan; the Gradle dependency
 * check is separate.
 */
class HeadlessBoundaryTest {
    private val sources = Path.of("src/main/kotlin/pl/rynasiewicz/mutationtesting")

    private val headlessPackages = listOf("controller", "report", "history", "discovery", "protocol", "config")

    /** The config files that stay in the IDE module, each with the reason it uses IntelliJ. */
    private val allowList = mapOf(
        "config/LocalOverridesIo.kt" to "reads and writes the local overrides through IDE virtual files",
        "config/ConfigNavigation.kt" to "opens a config value's source in the editor",
        "config/ConfigOverviewConfigurable.kt" to "the Settings page registration",
        "config/ConfigOverviewView.kt" to "the Settings page Swing view built from IDE components",
        "config/ConfigSchemaProviderFactory.kt" to "registers the JSON schema with the IDE's JSON support",
    )

    private val intellijImport = Regex("""^\s*import\s+(com\.intellij|org\.jetbrains\.(?!kotlin\.)[\w.]*(?:ide|annotations))\b""")
    private val fullyQualified = Regex("""\bcom\.intellij\.""")

    private fun violations(root: Path): List<String> {
        val out = mutableListOf<String>()
        for (pkg in headlessPackages) {
            val dir = root.resolve(pkg)
            if (!Files.isDirectory(dir)) continue
            Files.walk(dir).use { stream ->
                stream.filter { it.toString().endsWith(".kt") }.forEach { file ->
                    val rel = root.relativize(file).toString().replace('\\', '/')
                    if (rel in allowList) return@forEach
                    Files.readAllLines(file).forEachIndexed { i, line ->
                        if (line.contains("com.intellij") && (intellijImport.containsMatchIn(line) || fullyQualified.containsMatchIn(line))) {
                            out += "$rel:${i + 1}: ${line.trim()}"
                        }
                    }
                }
            }
        }
        return out
    }

    @Test
    fun `the headless packages import nothing from the IntelliJ Platform`() {
        assertTrue(Files.isDirectory(sources), "run from the ui project directory")
        assertEquals(emptyList<String>(), violations(sources))
    }

    @Test
    fun `an IntelliJ import in report is reported`(@TempDir tmp: Path) {
        val report = Files.createDirectories(tmp.resolve("report"))
        Files.writeString(report.resolve("Fixture.kt"), "package x\n\nimport com.intellij.openapi.project.Project\n")
        assertEquals(listOf("report/Fixture.kt:3: import com.intellij.openapi.project.Project"), violations(tmp))
    }

    @Test
    fun `a fully qualified IntelliJ reference in controller is reported`(@TempDir tmp: Path) {
        val dir = Files.createDirectories(tmp.resolve("controller"))
        Files.writeString(dir.resolve("Fixture.kt"), "val p: com.intellij.openapi.project.Project? = null\n")
        assertEquals(1, violations(tmp).size)
    }

    @Test
    fun `MutationConfig and ConfigSchema are not allow-listed and an IntelliJ import in them is reported`(@TempDir tmp: Path) {
        val dir = Files.createDirectories(tmp.resolve("config"))
        for (name in listOf("MutationConfig.kt", "ConfigSchema.kt")) {
            Files.writeString(dir.resolve(name), "import com.intellij.openapi.vfs.VirtualFile\n")
        }
        assertEquals(2, violations(tmp).size)
    }

    @Test
    fun `an allow-listed config file may import IntelliJ`(@TempDir tmp: Path) {
        val dir = Files.createDirectories(tmp.resolve("config"))
        Files.writeString(dir.resolve("LocalOverridesIo.kt"), "import com.intellij.openapi.vfs.VirtualFile\n")
        assertEquals(emptyList<String>(), violations(tmp))
    }

    @Test
    fun `every allow-listed file exists and really uses IntelliJ`() {
        for (rel in allowList.keys) {
            val file = sources.resolve(rel)
            assertTrue(Files.isRegularFile(file), "$rel is allow-listed but missing")
            assertTrue(Files.readString(file).contains("com.intellij"), "$rel no longer uses IntelliJ; remove it from the allow-list")
        }
    }
}
