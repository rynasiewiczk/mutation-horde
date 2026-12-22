package pl.rynasiewicz.mutationtesting.scan

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * The core and cli modules import nothing from the IntelliJ Platform (ADR 0002). The build is the
 * first check: neither module has the platform on its classpath. This is the text scan, which also
 * catches a stray import before a compile, and classifies the config files that stay in ui.
 */
class HeadlessBoundaryTest {
    private val module = Path.of("..")
    private val corePackage = module.resolve("core/src/main/kotlin/pl/rynasiewicz/mutationtesting")
    private val uiPackage = Path.of("src/main/kotlin/pl/rynasiewicz/mutationtesting")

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

    /** A quoted name, such as a class loader that refuses `com.intellij.`, is not a reference. */
    private fun withoutStrings(line: String) = line.replace(Regex("\"[^\"]*\""), "\"\"")

    /** Every `.kt` file under [root] that references IntelliJ, as `path:line: text`, skipping [skip]. */
    private fun violations(root: Path, skip: Set<String> = emptySet()): List<String> {
        if (!Files.isDirectory(root)) return emptyList()
        val out = mutableListOf<String>()
        Files.walk(root).use { stream ->
            stream.filter { it.toString().endsWith(".kt") }.sorted().forEach { file ->
                val rel = root.relativize(file).toString().replace('\\', '/')
                if (rel in skip) return@forEach
                Files.readAllLines(file).forEachIndexed { i, line ->
                    if (line.contains("com.intellij") && (intellijImport.containsMatchIn(line) || fullyQualified.containsMatchIn(withoutStrings(line)))) {
                        out += "$rel:${i + 1}: ${line.trim()}"
                    }
                }
            }
        }
        return out
    }

    @Test
    fun `core imports nothing from the IntelliJ Platform`() {
        assertTrue(Files.isDirectory(corePackage), "run from the ui project directory")
        assertEquals(emptyList<String>(), violations(corePackage))
    }

    @Test
    fun `core tests import nothing from the IntelliJ Platform`() {
        assertEquals(emptyList<String>(), violations(module.resolve("core/src/test/kotlin")))
    }

    @Test
    fun `cli imports nothing from the IntelliJ Platform`() {
        assertTrue(Files.isDirectory(module.resolve("cli/src")), "run from the ui project directory")
        assertEquals(emptyList<String>(), violations(module.resolve("cli/src")))
    }

    @Test
    fun `an IntelliJ import in a core file is reported`(@TempDir tmp: Path) {
        val report = Files.createDirectories(tmp.resolve("report"))
        Files.writeString(report.resolve("Fixture.kt"), "package x\n\nimport com.intellij.openapi.project.Project\n")
        assertEquals(listOf("report/Fixture.kt:3: import com.intellij.openapi.project.Project"), violations(tmp))
    }

    @Test
    fun `a fully qualified IntelliJ reference is reported`(@TempDir tmp: Path) {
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
        assertEquals(2, violations(tmp, allowList.keys).size)
    }

    @Test
    fun `an allow-listed config file may import IntelliJ`(@TempDir tmp: Path) {
        val dir = Files.createDirectories(tmp.resolve("config"))
        Files.writeString(dir.resolve("LocalOverridesIo.kt"), "import com.intellij.openapi.vfs.VirtualFile\n")
        assertEquals(emptyList<String>(), violations(tmp, allowList.keys))
    }

    @Test
    fun `every allow-listed file stays in ui, is absent from core, and really uses IntelliJ`() {
        for (rel in allowList.keys) {
            val file = uiPackage.resolve(rel)
            assertTrue(Files.isRegularFile(file), "$rel is allow-listed but missing from ui")
            assertTrue(Files.readString(file).contains("com.intellij"), "$rel no longer uses IntelliJ; remove it from the allow-list")
            assertTrue(!Files.exists(corePackage.resolve(rel)), "$rel is allow-listed and must not be in core")
        }
    }

    @Test
    fun `the config files left in ui are exactly the allow-listed ones`() {
        val ui = Files.list(uiPackage.resolve("config")).use { s -> s.map { "config/" + it.fileName }.toList() }
        assertEquals(allowList.keys, ui.toSet(), "a config file left in ui must be allow-listed")
    }

    @Test
    fun `core build script declares no IntelliJ Platform dependency`() {
        val build = Files.readString(module.resolve("core/build.gradle.kts"))
        val code = build.lines().filterNot { it.trim().startsWith("//") }.joinToString("\n")
        assertTrue(!code.contains("intellij", ignoreCase = true), "core/build.gradle.kts must not mention the IntelliJ Platform")
    }
}
