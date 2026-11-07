package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class WizardFixturesTest {
    @TempDir
    lateinit var root: Path

    private val dart = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }

    private fun fixture(descriptor: String, case: String, expected: String, project: Map<String, String> = mapOf("pubspec.yaml" to "name: demo\n")): Path {
        val dir = root.resolve(descriptor).resolve(case)
        project.forEach { (file, text) -> dir.resolve("project").resolve(file).also { it.parent.createDirectories() }.writeText(text) }
        dir.resolve("expected.json").writeText(expected)
        return dir
    }

    @Test
    fun `a new fixture folder is picked up without code change`() {
        fixture("dart_mutant", "plain", """{"committed":{}}""")
        fixture("dart_mutant", "second", """{"committed":{}}""")

        val found = WizardFixtures.discover(root).map { "${it.descriptorId}/${it.case}" }

        assertEquals(listOf("dart_mutant/plain", "dart_mutant/second"), found)
    }

    @Test
    fun `a descriptor without a fixture is named by the guard`() {
        fixture("dart_mutant", "plain", """{"committed":{}}""")

        val missing = WizardFixtures.unfixtured(AdapterDescriptors.bundled(), WizardFixtures.discover(root))

        assertEquals(listOf("pit-gradle", "pit-maven"), missing)
    }

    @Test
    fun `a fixture for an unknown descriptor is reported too`() {
        fixture("nope", "plain", """{"committed":{}}""")

        val missing = WizardFixtures.unfixtured(listOf(dart), WizardFixtures.discover(root))

        assertEquals(listOf("dart_mutant", "nope (no such descriptor)"), missing)
    }

    @Test
    fun `missing prerequisites are listed so the fixture is skipped`() {
        fixture("dart_mutant", "plain", """{"prerequisites":["here","gone"],"committed":{}}""")
        val f = WizardFixtures.discover(root).single()

        assertEquals(listOf("gone"), WizardFixtures.missingPrerequisites(f) { it == "here" })
        assertEquals(emptyList<String>(), WizardFixtures.missingPrerequisites(f) { true })
    }

    @Test
    fun `the diff names every differing key with expected and actual`() {
        val expected = ConfigJson.read("""{"a":1,"b":{"c":[1,2]},"gone":true}""")
        val actual = ConfigJson.read("""{"a":1,"b":{"c":[1,3]},"extra":"x"}""")

        val diff = WizardFixtures.diff(expected, actual)

        assertEquals(
            listOf(
                "/b/c/1: expected 2, got 3",
                "/extra: expected (absent), got \"x\"",
                "/gone: expected true, got (absent)",
            ),
            diff,
        )
        assertEquals(emptyList<String>(), WizardFixtures.diff(expected, expected))
    }

    @Test
    fun `generation with default answers splits committed and local`() {
        val f = WizardFixtures.discover(root.also { fixture("dart_mutant", "plain", """{"committed":{}}""") }).single()

        val generated = WizardFixtures.generate(f)

        val workspace = generated.committed["workspaces"].single()
        assertEquals("project", workspace["name"].asText())
        assertEquals(".", workspace["root"].asText())
        assertTrue("--package\",\"demo\"" in workspace["adapter"]["run"].toString(), workspace.toString())
        assertEquals(1, generated.local["workspaces"][0]["defaults"]["jobs"].asInt())
    }

    @Test
    fun `absence check flags a built-in default and a machine path in the committed file`() {
        val committed = ConfigJson.read(
            """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"a","root":".",
               "tests":{"learn":true,"include":["t/**"]},"storage":{"reports":"C:\\out"}}]}""",
        )

        val violations = WizardFixtures.absenceViolations(committed)

        assertEquals(2, violations.size, violations.toString())
        assertTrue(violations.any { "/workspaces/0/tests/learn" in it && "default" in it }, violations.toString())
        assertTrue(violations.any { "/workspaces/0/storage/reports" in it && "Absolute" in it }, violations.toString())
    }

    @Test
    fun `a generated committed file has no absence violations`() {
        val f = WizardFixtures.discover(root.also { fixture("dart_mutant", "plain", """{"committed":{}}""") }).single()

        assertEquals(emptyList<String>(), WizardFixtures.absenceViolations(WizardFixtures.generate(f).committed))
    }

    @Test
    fun `check reports the diff of a mismatching fixture`() {
        fixture("dart_mutant", "plain", """{"committed":{"configVersion":99}}""")
        val f = WizardFixtures.discover(root).single()

        val problems = WizardFixtures.check(f, WizardFixtures.generate(f))

        assertTrue(problems.any { it.startsWith("committed /configVersion: expected 99, got 1") }, problems.toString())
        assertTrue(Files.isDirectory(f.project))
    }
}
