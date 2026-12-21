package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.controller.Fingerprint
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import pl.rynasiewicz.mutationtesting.discovery.RelatedTests
import pl.rynasiewicz.mutationtesting.discovery.TestSelection
import java.nio.file.Files
import java.nio.file.Path

/** This repo's own `.mutation-controller.json`, the config dogfooding the dart_mutant adapter. */
class RepoConfigTest {
    @org.junit.jupiter.api.BeforeEach
    fun onlyInTheMonorepo() = org.junit.jupiter.api.Assumptions.assumeTrue(Files.exists(committed), "mobile/app's own config is not part of this repository")

    /** Gradle runs tests from `mobile/app/tool/mutation/ui`; the IDE project, and so the config, is `mobile/app`. */
    private val repoRoot: Path = Path.of("../../../../..").toAbsolutePath().normalize()
    private val appRoot: Path = repoRoot.resolve("mobile/app")
    private val committed = appRoot.resolve(ConfigFiles.COMMITTED)
    private val example = appRoot.resolve(ConfigFiles.LOCAL + ".example")
    private val spec = repoRoot.resolve("mobile/app/docs/conductor_tracks_completed/mutation-controller/mobile_mutationcontroller_20261026/spec.md")

    private fun tree(): JsonNode = ConfigJson.read(Files.readString(committed))

    @Test
    fun `the committed file validates on its own`() {
        val result = ConfigLoader.load(copyOf(committed), emptyList())
        assertEquals(emptyList<LocatedError>(), result.errors)
    }

    @Test
    fun `the committed file validates with the example local file`(@TempDir dir: Path) {
        Files.copy(committed, dir.resolve(ConfigFiles.COMMITTED))
        Files.copy(example, dir.resolve(ConfigFiles.LOCAL))
        assertEquals(emptyList<LocatedError>(), ConfigLoader.load(dir, emptyList()).errors)
    }

    @Test
    fun `the committed file holds no absolute path`() {
        assertEquals(emptyList<ConfigError>(), ConfigLayers.layerErrors(LayerSource.COMMITTED, tree()))
    }

    @Test
    fun `the committed config lists targets and related tests through list_targets`() {
        val adapter = loadedWorkspace().adapter!!
        for (os in listOf(Os.WINDOWS, Os.LINUX)) {
            assertEquals(
                listOf(dart(os), "run", "\${workspaceRoot}/.mutation/adapters/dart_mutant/bin/list_targets.dart", "--package", "photomatch_fieldtest", "--workspace", "\${workspaceRoot}"),
                adapter.forOs(os).listTargets,
                "$os",
            )
        }
    }

    @Test
    fun `the machine-specific local file is gitignored`() {
        val ignored = Files.readAllLines(repoRoot.resolve(".gitignore")).map { it.trim() }
        assertTrue(ConfigFiles.LOCAL in ignored)
        assertFalse(ConfigFiles.COMMITTED in ignored)
    }

    @Test
    fun `with no local file the merged values equal today's plugin and run sh defaults`() {
        val workspace = ConfigLoader.load(copyOf(committed), emptyList()).config!!.workspaces!!.single { it.name == "app" }
        assertEquals(".", workspace.root)
        assertEquals(160, workspace.defaults!!.timeout)
        // dart_mutant declares neither sample nor nested (spec § Out of scope).
        assertNull(workspace.defaults!!.sample)
        assertNull(workspace.defaults!!.jobs) // machine-specific: set in the local file
        assertNull(workspace.defaults!!.nested)
        assertEquals(300, workspace.timeouts?.listTargets) // built-in default
        assertEquals(120, workspace.timeouts?.describe) // built-in default; a cold `dart run` of describe can approach 60 s
        assertEquals(1, workspace.concurrency!!.parallelRuns) // built-in default
        assertEquals("mutation-reports/runs", workspace.storage!!.reports)
        assertEquals(listOf("**/*.g.dart", "**/*.freezed.dart", "**/*.mocks.dart", "**/generated/**"), workspace.sources!!.exclude)
        assertEquals(false, workspace.adapter!!.mutatesInPlace)
        assertFalse(Capability.STABLE_IDS in workspace.adapter!!.capabilities!!)
        assertTrue(Capability.MUTANT_TARGET in workspace.adapter!!.capabilities!!)
    }

    @Test
    fun `the dart_mutant adapter entry declares parallelJobs`() {
        assertTrue(Capability.PARALLEL_JOBS in loadedWorkspace().adapter!!.capabilities!!)
    }

    @Test
    fun `the default statusMap is kept`() {
        assertTrue(tree().at("/workspaces/0/results/statusMap").isMissingNode)
    }

    /**
     * Each area of spec.md "Hard-coded today" maps to the config pointers that now hold it, or to the
     * reason it is not configuration.
     */
    private val hardCodedToday: Map<String, Pair<List<String>, String?>> = mapOf(
        "Paths" to (
            listOf("/workspaces/0/root", "/workspaces/0/adapter/run", "/workspaces/0/storage/reports") to
                "HISTORY.md is adapter output (run.sh --history); the Git Bash path is machine-specific, so it is in the local file; the plugin zip pattern goes with Update Plugin; the temp-file prefix is the controller's own eventsFile."
            ),
        "Layout" to (
            listOf("/workspaces/0/sources/include", "/workspaces/0/tests/include", "/workspaces/0/tests/preset") to
                "The package name and pubspec.yaml are read by the adapter."
            ),
        "Excludes" to (listOf("/workspaces/0/sources/exclude") to null),
        "Numbers" to (
            listOf(
                "/workspaces/0/defaults/timeout",
            ) to "Jobs is machine-specific, so it is in the local file. One run at a time is the built-in concurrency.parallelRuns default, so the committed file leaves it out."
            ),
        "Commands" to (
            listOf("/workspaces/0/adapter/run") to
                "tree.dart leaves the config: related tests come from the naming rule and learned links; flutter test runs leave the plugin; ./gradlew buildPlugin goes with Update Plugin; the Git Bash PATH prefix is the local file's windows override."
            ),
        "Env vars" to (emptyList<String>() to "DART_MUTANT_TESTS, DART_MUTANT_PROGRESS and the ; separator are between run.sh and its shim, inside the adapter."),
        "Parsing" to (
            emptyList<String>() to
                "The noise patterns went with the adapter (no console scraping); the progress regex is replaced by protocol events; the HISTORY table belongs to the adapter."
            ),
        "Results" to (emptyList<String>() to "Score and Timeout-as-killed are Stryker's definitions in the controller; statusMap presentation keeps the built-in default."),
        "Heuristics" to (emptyList<String>() to "The test-start regex and Dart keyword list are language knowledge, so they move into the adapter."),
        "Text" to (emptyList<String>() to "The survivors prompt is no longer set in the committed config; the built-in prompt applies."),
    )

    @Test
    fun `every hard-coded area of the spec has a config value or a reason`() {
        val text = Files.readString(spec)
        val section = text.substringAfter("## Hard-coded today").substringBefore("\n## ")
        val areas = section.lines()
            .filter { it.startsWith("| ") && !it.startsWith("| Area") && !it.startsWith("|---") }
            .map { it.split('|')[1].trim() }
        assertEquals(areas.toSet(), hardCodedToday.keys)
        val tree = tree()
        for ((area, entry) in hardCodedToday) {
            val (pointers, reason) = entry
            assertTrue(pointers.isNotEmpty() || !reason.isNullOrBlank(), "$area has neither a value nor a reason")
            for (pointer in pointers) assertFalse(tree.at(pointer).isMissingNode, "$area: $pointer missing")
        }
    }

    private val runTail = listOf(
        "run", "\${workspaceRoot}/.mutation/adapters/dart_mutant/bin/adapter.dart",
        "--lib", "lib", "--test-dir", "test", "--package", "photomatch_fieldtest",
        "--exclude", "**/*.g.dart", "--exclude", "**/*.freezed.dart", "--exclude", "**/*.mocks.dart", "--exclude", "**/generated/**",
        "--target", "\${target}", "--tests", "\${tests}", "--timeout", "\${timeout}", "--jobs", "\${jobs}",
        "--events", "\${eventsFile}", "--report", "\${reportPath}", "--history", "mutation-reports/HISTORY.md",
    )

    /** The run argv as it was written out per OS before the `executable` override existed. */
    private fun expectedRun(os: Os) = listOf(dart(os)) + runTail

    private fun dart(os: Os) = if (os == Os.WINDOWS) "dart.bat" else "dart"

    private fun loadedWorkspace(): Workspace {
        val result = ConfigLoader.load(copyOf(committed), emptyList())
        val found = result.config?.workspaces.orEmpty()
        return found.singleOrNull { it.name == "app" }
            ?: fail("Workspace 'app' not found in $committed. Found: ${found.map { it.name }}; config errors: ${result.errors.map { it.message }}. A wizard re-run may have renamed or dropped it.")
    }

    @Test
    fun `the merged run and describe argv are unchanged on Windows and Unix`() {
        val adapter = loadedWorkspace().adapter!!
        for (os in listOf(Os.WINDOWS, Os.LINUX)) {
            assertEquals(expectedRun(os), adapter.forOs(os).run, "$os")
            assertEquals(listOf(dart(os), "run", "\${workspaceRoot}/.mutation/adapters/dart_mutant/bin/describe.dart"), adapter.forOs(os).describe, "$os")
        }
    }

    @Test
    fun `the run argv fingerprint is the Unix argv on both OSes`() {
        val workspace = loadedWorkspace()
        val unix = workspace.copy(adapter = workspace.adapter!!.copy(run = expectedRun(Os.LINUX), windows = null, unix = null))
        val expected = Fingerprint.of(unix, appRoot, emptyMap(), 1, Os.LINUX).keys.getValue(Fingerprint.RUN_ARGV)
        for (os in listOf(Os.WINDOWS, Os.LINUX)) {
            assertEquals(expected, Fingerprint.of(workspace, appRoot, emptyMap(), 1, os).keys.getValue(Fingerprint.RUN_ARGV), "$os")
        }
    }

    @Test
    fun `the committed windows override holds only the executable`() {
        assertEquals(listOf("executable"), tree().at("/workspaces/0/adapter/windows").fieldNames().asSequence().toList())
    }

    private fun copyOf(file: Path): Path {
        val dir = Files.createTempDirectory("repo-config")
        Files.copy(file, dir.resolve(file.fileName))
        return dir
    }
}
