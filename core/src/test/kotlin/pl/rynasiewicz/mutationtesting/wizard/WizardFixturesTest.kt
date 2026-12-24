package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.config.ConfigVersionGuard
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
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

        assertEquals(listOf("pit-gradle", "pit-maven", "stryker-net", "strykerjs-js", "strykerjs-ts"), missing)
    }

    @Test
    fun `a fixture for an unknown descriptor is reported too`() {
        fixture("nope", "plain", """{"committed":{}}""")

        val missing = WizardFixtures.unfixtured(listOf(dart), WizardFixtures.discover(root))

        assertEquals(listOf("dart_mutant", "nope (no such descriptor)"), missing)
    }

    private val pitGradle = WizardFixture("pit-gradle", "plain", Path.of("."), ConfigJson.read("{}"))

    private fun javaPrinting(output: VersionProbe.Output) = VersionProbe { argv, _, _ ->
        if (argv.first() == "java") output else VersionProbe.Output.NotStarted
    }

    @Test
    fun `a tool the descriptor needs that is missing skips the fixture, naming it`() {
        val gate = WizardFixtures.toolGate(pitGradle, javaPrinting(VersionProbe.Output.NotStarted))

        val skip = assertInstanceOf(WizardFixtures.ToolGate.Skip::class.java, gate)
        assertTrue("java" in skip.reason, skip.reason)
    }

    @Test
    fun `a tool below the descriptor's minimum version fails the fixture instead of skipping it`() {
        val gate = WizardFixtures.toolGate(pitGradle, javaPrinting(VersionProbe.Output.Exited(0, "", "openjdk version \"17.0.2\"")))

        val tooOld = assertInstanceOf(WizardFixtures.ToolGate.TooOld::class.java, gate)
        assertTrue("17.0.2 is below 21" in tooOld.reason, tooOld.reason)
    }

    @Test
    fun `the stryker-net fixtures are skipped without dotnet`() {
        val noDotnet = VersionProbe { _, _, _ -> VersionProbe.Output.NotStarted }
        val cases = WizardFixtures.discover().filter { it.descriptorId == "stryker-net" }
        assertEquals(listOf("solution", "solution-less"), cases.map { it.case })

        for (fixture in cases) {
            val skip = assertInstanceOf(WizardFixtures.ToolGate.Skip::class.java, WizardFixtures.toolGate(fixture, noDotnet))
            assertTrue("dotnet: dotnet --version could not be started" in skip.reason, skip.reason)
        }
    }

    @Test
    fun `tools at or above the minimum let the fixture run`() {
        val gate = WizardFixtures.toolGate(pitGradle, javaPrinting(VersionProbe.Output.Exited(0, "", "openjdk version \"21.0.4\"")))

        assertEquals(WizardFixtures.ToolGate.Ready, gate)
    }

    @Test
    fun `no fixture keeps its own prerequisite list`() {
        val listed = WizardFixtures.discover().filter { it.expected.has("prerequisites") }

        assertEquals(emptyList<WizardFixture>(), listed)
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
    fun `absence check flags a default nested two levels down`() {
        val committed = ConfigJson.read(
            """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"a","root":".",
               "concurrency":{"parallelRuns":2},"timeouts":{"describe":120}}]}""",
        )

        assertEquals(listOf("/workspaces/0/timeouts/describe: equals the built-in default 120"), WizardFixtures.absenceViolations(committed))
    }

    @Test
    fun `absence check flags a machine path embedded in an adapter argv element`() {
        val committed = ConfigJson.read(
            """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"a","root":".",
               "adapter":{"run":["dart","--x=C:\\y"]}}]}""",
        )

        val violations = WizardFixtures.absenceViolations(committed)

        assertEquals(1, violations.size, violations.toString())
        assertTrue("/workspaces/0/adapter/run" in violations.single(), violations.toString())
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

        assertTrue(problems.any { it.startsWith("committed /configVersion: expected 99, got ${ConfigVersionGuard.CURRENT}") }, problems.toString())
        assertTrue(Files.isDirectory(f.project))
    }

    @Test
    fun `the tool versions a contract cell tests replace the ones the fixture's build files name`() {
        val gradle = root.resolve("gradle").also { it.createDirectories() }
        gradle.resolve("build.gradle.kts").writeText("pitest {\n    pitestVersion = \"1.30.1\"\n    junit5PluginVersion = \"1.2.3\"\n}\n")
        val maven = root.resolve("maven").also { it.createDirectories() }
        maven.resolve("pom.xml").writeText(
            "<pitestVersion>1.30.1</pitestVersion>\n<artifactId>pitest-maven</artifactId>\n  <version>1.30.1</version>\n" +
                "<artifactId>pitest-junit5-plugin</artifactId>\n  <version>1.2.3</version>\n" +
                "<artifactId>pitest-entry</artifactId>\n  <version>1.30.1</version>\n<artifactId>pit-listener</artifactId>\n  <version>1.1.4</version>\n",
        )
        val dotnet = root.resolve("dotnet").also { it.resolve(".config").createDirectories() }
        dotnet.resolve(".config/dotnet-tools.json").writeText("""{"tools": {"dotnet-stryker": {"version": "5.0.0", "commands": ["dotnet-stryker"]}}}""")
        val node = root.resolve("node").also { it.createDirectories() }
        node.resolve("package.json").writeText(
            """{"devDependencies": {"@stryker-mutator/core": "^10.1.1", "@stryker-mutator/vitest-runner": "^10.1.1", "vitest": "^3.0.0"}}""",
        )
        val expected = mapOf("pitest" to "1.30.0", "dotnet-stryker" to "5.2.0", "@stryker-mutator/core" to "10.1.1")

        assertEquals(listOf(gradle.resolve("build.gradle.kts")), WizardFixtures.pinToolVersions(gradle, expected))
        assertEquals("pitest {\n    pitestVersion = \"1.30.0\"\n    junit5PluginVersion = \"1.2.3\"\n}\n", Files.readString(gradle.resolve("build.gradle.kts")))
        WizardFixtures.pinToolVersions(maven, expected)
        val pom = Files.readString(maven.resolve("pom.xml"))
        assertEquals(3, Regex("1\\.30\\.0").findAll(pom).count(), pom)
        assertTrue("1.30.1" !in pom && "<version>1.2.3</version>" in pom && "<version>1.1.4</version>" in pom, pom)
        WizardFixtures.pinToolVersions(dotnet, expected)
        assertTrue("\"version\": \"5.2.0\"" in Files.readString(dotnet.resolve(".config/dotnet-tools.json")))
        WizardFixtures.pinToolVersions(node, expected)
        assertEquals(
            """{"devDependencies": {"@stryker-mutator/core": "10.1.1", "@stryker-mutator/vitest-runner": "10.1.1", "vitest": "^3.0.0"}}""",
            Files.readString(node.resolve("package.json")),
        )
        // Nothing expected: the fixture keeps its own versions.
        assertEquals(emptyList<Path>(), WizardFixtures.pinToolVersions(dotnet, emptyMap()))
    }
}
