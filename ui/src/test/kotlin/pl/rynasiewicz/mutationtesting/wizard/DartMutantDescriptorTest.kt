package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.FileSystems
import java.nio.file.Path

class DartMutantDescriptorTest {
    private val descriptor = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }

    private fun tool(id: String) = descriptor.prerequisites.filterIsInstance<Prerequisite.Tool>().single { it.id == id }

    @Test
    fun `it passes the descriptor schema`() {
        val loaded = AdapterDescriptors.parse(javaClass.getResource("${AdapterDescriptors.RESOURCE_ROOT}/dart_mutant.json")!!.readText())
        assertTrue(loaded is DescriptorLoad.Ok, loaded.toString())
    }

    @Test
    fun `it extracts the bundled dart_mutant adapter`() {
        assertEquals("dart_mutant", descriptor.adapter)
        assertEquals(listOf("pubspec.yaml"), descriptor.markers)
        val bundled = BundledAdapters.bundle("dart_mutant").files
        val matched = bundled.filter { file -> descriptor.extractInclude.any { glob(it).matches(Path.of(file)) } }
        assertTrue("bin/adapter.dart" in matched && "bin/describe.dart" in matched && "pubspec.yaml" in matched, matched.toString())
    }

    @Test
    fun `dart_mutant and flutter are tool prerequisites with an install hint`() {
        assertEquals(listOf("dart_mutant", "--version"), tool("dartMutant").command)
        assertTrue("dart pub global activate dart_mutant" in tool("dartMutant").hint)
        assertEquals(listOf("flutter", "--version"), tool("flutter").command)
        assertEquals("flutter.bat", tool("flutter").windowsExecutable)
    }

    @Test
    fun `dart pub get in the extracted adapter is a prerequisite`() {
        val pubGet = descriptor.prerequisites.filterIsInstance<Prerequisite.File>().single()
        assertEquals("\${adapterDir}/.dart_tool/package_config.json", pubGet.path)
        assertTrue("dart pub get" in pubGet.hint && "\${adapterDir}" in pubGet.hint, pubGet.hint)
    }

    @Test
    fun `the package question defaults from pubspec name and feeds --package`() {
        val question = descriptor.questions.single { it.id == "package" }
        assertEquals("pubspec.yaml", question.defaultFrom?.file)
        val run = descriptor.workspace["adapter"]["run"].map { it.asText() }
        assertEquals("\${answer:package}", run[run.indexOf("--package") + 1])
    }

    @Test
    fun `it does not mutate in place`() {
        assertEquals(false, descriptor.workspace["adapter"]["mutatesInPlace"].asBoolean())
    }

    private fun glob(pattern: String) = FileSystems.getDefault().getPathMatcher("glob:$pattern")
}
