package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import pl.rynasiewicz.mutationtesting.config.AbsolutePaths
import pl.rynasiewicz.mutationtesting.config.BuiltInDefaults
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigMerge
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.io.path.isDirectory
import kotlin.io.path.name

/**
 * One fresh-project fixture: `wizard-fixtures/<descriptorId>/<case>/` holding `project/` (the minimal
 * project the wizard is run on) and `expected.json`:
 * `{"prerequisites": [executables on PATH], "copy": {...}, "setup": [...], "committed": {...}, "local": {...}, "targets": N}`.
 * `local` and `targets` are optional; `committed` is compared whole.
 */
data class WizardFixture(val descriptorId: String, val case: String, val dir: Path, val expected: JsonNode) {
    val project: Path get() = dir.resolve("project")
    val prerequisites: List<String> get() = expected.path("prerequisites").map { it.asText() }
    override fun toString() = "$descriptorId/$case"
}

/** Runs the headless wizard steps on fixtures and compares what they write with `expected.json`. */
object WizardFixtures {
    val RESOURCES: Path = Path.of("src/test/resources/wizard-fixtures")

    /** Fixtures write `jobs` from this core count, so the local file does not depend on the test machine. */
    const val CORES = 4

    fun discover(root: Path = RESOURCES): List<WizardFixture> = dirs(root).flatMap { descriptor ->
        dirs(descriptor).map { case ->
            WizardFixture(descriptor.name, case.name, case, ConfigJson.read(Files.readString(case.resolve("expected.json"))))
        }
    }

    private fun dirs(path: Path): List<Path> = Files.list(path).use { s -> s.filter { it.isDirectory() }.sorted().toList() }

    /** Descriptors with no fixture, then fixtures naming no descriptor. */
    fun unfixtured(descriptors: List<AdapterDescriptor>, fixtures: List<WizardFixture>): List<String> {
        val covered = fixtures.map { it.descriptorId }.toSet()
        val known = descriptors.map { it.id }.toSet()
        return descriptors.map { it.id }.filter { it !in covered } + (covered - known).sorted().map { "$it (no such descriptor)" }
    }

    fun missingPrerequisites(fixture: WizardFixture, onPath: (String) -> Boolean = ::onPath): List<String> =
        fixture.prerequisites.filterNot(onPath)

    /** An executable found in a PATH folder, with any of `PATHEXT`'s extensions on Windows. */
    fun onPath(executable: String): Boolean {
        val extensions = listOf("") + System.getenv("PATHEXT").orEmpty().split(File.pathSeparatorChar).filter { it.isNotEmpty() }
        return System.getenv("PATH").orEmpty().split(File.pathSeparatorChar).filter { it.isNotEmpty() }.any { folder ->
            extensions.any { ext -> Files.isRegularFile(Path.of(folder, executable + ext)) }
        }
    }

    /**
     * Copies the fixture's `project/` into [into], then each `copy` entry (`{"<dest>": "<source>"}`,
     * the source a file or folder relative to the plugin project, so wrappers are not duplicated).
     */
    fun materialize(fixture: WizardFixture, into: Path): Path {
        if (Files.isDirectory(fixture.project)) copyTree(fixture.project, into)
        fixture.expected.path("copy").properties().forEach { (dest, source) -> copyTree(Path.of(source.asText()), into.resolve(dest)) }
        return into
    }

    private fun copyTree(from: Path, to: Path) {
        Files.walk(from).use { paths ->
            paths.forEach { source ->
                val target = to.resolve(from.relativize(source).toString())
                if (Files.isDirectory(source)) {
                    Files.createDirectories(target)
                } else {
                    Files.createDirectories(target.parent)
                    Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
                }
            }
        }
    }

    /**
     * The fixture's `setup` commands, the steps a prerequisite hint tells the user to run
     * (`{"dir": "${adapterDir}", "command": "...", "windows": "..."}`), run in a shell under [root].
     */
    fun setup(fixture: WizardFixture, root: Path, timeout: Duration = Duration.ofMinutes(10)) {
        val windows = System.getProperty("os.name").startsWith("Windows")
        for (step in fixture.expected.path("setup")) {
            val dir = Path.of(step["dir"].asText().replace("\${adapterDir}", root.resolve(DescriptorWorkspace.adapterDir(adapter(fixture))).toString()))
            val command = if (windows) step["windows"]?.asText() ?: step["command"].asText() else step["command"].asText()
            val argv = if (windows) listOf("cmd", "/c", command) else listOf("sh", "-c", command)
            val log = Files.createTempFile("wizard-fixture-setup", ".log")
            val process = ProcessBuilder(argv).directory(dir.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start()
            process.outputStream.close()
            check(process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) { "$fixture: setup '$command' timed out" }
            check(process.exitValue() == 0) { "$fixture: setup '$command' in $dir exited with ${process.exitValue()}:\n${Files.readString(log)}" }
        }
    }

    private fun adapter(fixture: WizardFixture) = AdapterDescriptors.bundled().single { it.id == fixture.descriptorId }.adapter

    /**
     * The wizard with every prefill accepted: detection on [projectDir], its checked proposal for the
     * fixture's descriptor, default answers, `jobs` from [CORES], then the committed/local split.
     */
    fun generate(
        fixture: WizardFixture,
        projectDir: Path = fixture.project,
        descriptors: List<AdapterDescriptor> = AdapterDescriptors.bundled(),
    ): GeneratedConfig {
        val project = projectDir.toAbsolutePath().normalize()
        val detected = WorkspaceDetection.detect(project, descriptors, project)
        val proposal = detected.proposals.singleOrNull { it.checked && it.descriptor.id == fixture.descriptorId }
            ?: error("$fixture: no checked ${fixture.descriptorId} proposal in ${detected.proposals}, skipped ${detected.skipped}")
        val root = project.resolve(proposal.root)
        val answers = DescriptorWorkspace.defaultAnswers(proposal.descriptor, root)
        val generated = DescriptorWorkspace.generate(proposal.descriptor, proposal.name, proposal.root, answers)
        val wrapper = ConfigJson.mapper.createObjectNode().also { it.putArray("workspaces").add(generated) }
        val workspace = ConfigMerge.merge(BuiltInDefaults.tree, listOf(wrapper))["workspaces"][0] as ObjectNode
        workspace.with("defaults").put("jobs", ConfigGenerator.defaultJobs(CORES))
        val model = ConfigJson.mapper.createObjectNode().put("configVersion", 1).put("protocolVersion", 1)
            .also { it.putArray("workspaces").add(workspace) }
        return ConfigGenerator.generate(model)
    }

    /** Every mismatch between [generated] and the fixture's expectations, plus every absence violation. */
    fun check(fixture: WizardFixture, generated: GeneratedConfig): List<String> {
        val committed = diff(fixture.expected.path("committed"), generated.committed).map { "committed $it" }
        val local = fixture.expected["local"]?.let { diff(it, generated.local).map { d -> "local $d" } }.orEmpty()
        return committed + local + absenceViolations(generated.committed)
    }

    /** One line per JSON pointer where [expected] and [actual] differ, sorted. */
    fun diff(expected: JsonNode, actual: JsonNode): List<String> = diffAt("", expected, actual).sorted()

    private fun diffAt(at: String, expected: JsonNode?, actual: JsonNode?): List<String> = when {
        expected == actual -> emptyList()
        expected != null && actual != null && expected.isObject && actual.isObject ->
            (expected.properties().map { it.key } + actual.properties().map { it.key }).toSortedSet()
                .flatMap { key -> diffAt("$at/$key", expected[key], actual[key]) }
        expected != null && actual != null && expected.isArray && actual.isArray ->
            (0 until maxOf(expected.size(), actual.size())).flatMap { diffAt("$at/$it", expected[it], actual[it]) }
        else -> listOf("$at: expected ${shown(expected)}, got ${shown(actual)}")
    }

    private fun shown(node: JsonNode?) = node?.toString() ?: "(absent)"

    /** A committed workspace value equal to its built-in default, or a machine path anywhere in the committed file. */
    fun absenceViolations(committed: JsonNode): List<String> {
        val defaults = committed.path("workspaces").flatMapIndexed { i, w -> defaultsIn(w, BuiltInDefaults.tree, "/workspaces/$i") }
        val paths = AbsolutePaths.find(committed).map { "${it.pointer}: ${it.message}" }
        return defaults + paths
    }

    private fun defaultsIn(node: JsonNode, defaults: JsonNode, at: String): List<String> =
        defaults.properties().flatMap { (key, default) ->
            val value = node[key] ?: return@flatMap emptyList()
            when {
                value == default -> listOf("$at/$key: equals the built-in default $default")
                value.isObject && default.isObject -> defaultsIn(value, default, "$at/$key")
                else -> emptyList()
            }
        }
}
