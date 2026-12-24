package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.config.ConfigVersionGuard
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import pl.rynasiewicz.mutationtesting.config.ConfigLayers
import pl.rynasiewicz.mutationtesting.config.LayerSource
import pl.rynasiewicz.mutationtesting.config.BuiltInDefaults
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigMerge
import pl.rynasiewicz.mutationtesting.contract.ContractGate
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.isDirectory
import kotlin.io.path.name

/**
 * One fresh-project fixture: `wizard-fixtures/<descriptorId>/<case>/` holding `project/` (the minimal
 * project the wizard is run on) and `expected.json`:
 * `{"missingInBuild": [ids], "copy": {...}, "committed": {...}, "local": {...}, "targets": N, "verifiedTargets": M}`.
 * `local`, `targets` and `verifiedTargets` are optional; `committed` is compared whole. `targets` is what discovery
 * finds from the sources globs; `verifiedTargets`, when the adapter's listTargets also lists folders, is the count
 * the wizard's verification reports (`targets` otherwise).
 */
data class WizardFixture(val descriptorId: String, val case: String, val dir: Path, val expected: JsonNode) {
    val project: Path get() = dir.resolve("project")
    /** Build-file prerequisites the project lacks: a vanilla project before the user adds the snippet. */
    val missingInBuild: List<String> get() = expected.path("missingInBuild").map { it.asText() }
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

    /** Whether a fixture's tools allow it to run; only the descriptor's tool prerequisites are probed. */
    sealed interface ToolGate {
        data object Ready : ToolGate

        /** A tool is not installed: the fixture is skipped. */
        data class Skip(val reason: String) : ToolGate

        /** A tool is installed but older than the descriptor allows: the fixture fails, it does not hide. */
        data class TooOld(val reason: String) : ToolGate
    }

    fun toolGate(fixture: WizardFixture, probe: VersionProbe = VersionProbe.process()): ToolGate {
        val descriptor = AdapterDescriptors.bundled().single { it.id == fixture.descriptorId }
        // A fixture that only has `copy` entries has no project folder yet; probe from the fixture folder then.
        val dir = if (Files.isDirectory(fixture.project)) fixture.project else fixture.dir
        val tools = PrerequisiteCheck.check(descriptor, dir.toAbsolutePath(), probe = probe)
            .filter { it.prerequisite is Prerequisite.Tool }
        fun shown(results: List<PrerequisiteCheck.Result>) =
            results.joinToString("; ") { "${(it.prerequisite as Prerequisite.Tool).command.first()}: ${it.detail}" }
        val old = tools.filter { it.status == PrerequisiteCheck.Status.TOO_OLD }
        if (old.isNotEmpty()) return ToolGate.TooOld("$fixture: ${shown(old)}")
        val missing = tools.filter { it.status == PrerequisiteCheck.Status.MISSING }
        return if (missing.isEmpty()) ToolGate.Ready else ToolGate.Skip("$fixture skipped, not installed: ${shown(missing)}")
    }

    /** The descriptor's build-file prerequisites that fail on [project]; no tool is probed. */
    fun failingBuildPrerequisites(fixture: WizardFixture, project: Path): List<PrerequisiteCheck.Result> {
        val descriptor = AdapterDescriptors.bundled().single { it.id == fixture.descriptorId }
        val noTools = VersionProbe { _, _, _ -> VersionProbe.Output.NotStarted }
        return PrerequisiteCheck.check(descriptor, project, probe = noTools)
            .filter { it.prerequisite is Prerequisite.BuildFileContains && it.status != PrerequisiteCheck.Status.OK }
    }

    /**
     * A vanilla PIT fixture after the user follows the `listener` hint, which carries the whole setup: Gradle gets
     * the hint's `plugins` lines in its own `plugins` block and the rest appended, its base package for
     * `your.base.package`; Maven gets the hint's `<plugin>` elements under `<build><plugins>` and the empty
     * properties it names under `<properties>`. Returns the hint applied. Only the build file is changed.
     */
    fun applyListenerHint(fixture: WizardFixture, project: Path, basePackage: String = "demo"): String {
        val hint = failingBuildPrerequisites(fixture, project).single { it.prerequisite.id == "listener" }.hint
        when (fixture.descriptorId) {
            "pit-gradle" -> {
                val code = hint.substringAfter("\n\n").replace("your.base.package", basePackage)
                val plugins = Regex("""(?s)^plugins \{\n(.*?)\n}\n""").find(code) ?: error("no plugins block in the hint:\n$hint")
                val build = project.resolve("build.gradle.kts")
                val text = Files.readString(build)
                check("plugins {\n" in text) { "$build has no plugins block" }
                Files.writeString(build, text.replaceFirst("plugins {\n", "plugins {\n${plugins.groupValues[1]}\n") + "\n" + code.removePrefix(plugins.value))
            }
            "pit-maven" -> {
                val code = hint.substring(hint.indexOf("<plugin>"))
                val properties = Regex("""empty properties ([^<]*?) under <properties>""").find(hint.replace('\n', ' '))
                    ?.groupValues?.get(1)?.split(", ", " and ")?.map { it.trim() } ?: error("no property list in the hint:\n$hint")
                val pom = project.resolve("pom.xml")
                val text = Files.readString(pom)
                check("</properties>" in text && "<build>" !in text) { "$pom: expected <properties> and no <build>" }
                Files.writeString(pom, text
                    .replaceFirst("</properties>", properties.joinToString("") { "  <$it/>\n  " } + "</properties>")
                    .replaceFirst("</project>", "  <build>\n    <plugins>\n$code\n    </plugins>\n  </build>\n</project>"))
            }
            else -> error("$fixture is not a PIT fixture")
        }
        return hint
    }

    /**
     * Pins the tool versions a materialized fixture's build files name to the ones this contract run tests ([expected],
     * from `-PexpectToolVersions`), so the release matrix's oldest and newest cells (spec 13) run what they claim:
     * `pitestVersion` in a Gradle build, the PIT artifacts and the `pitestVersion` property in a pom, `dotnet-stryker`
     * in a local tool manifest, each `@stryker-mutator` package in a `package.json`. A tool not in [expected] keeps
     * the fixture's own version. Returns the files changed.
     */
    fun pinToolVersions(project: Path, expected: Map<String, String> = ContractGate.expectedToolVersions()): List<Path> {
        val pins = buildList {
            expected["pitest"]?.let { v ->
                add(Triple("build.gradle.kts", Regex("""(pitestVersion\s*=\s*")[^"]+(")"""), v))
                add(Triple("pom.xml", Regex("""(<pitestVersion>)[^<]+(</pitestVersion>)"""), v))
                add(Triple("pom.xml", Regex("""(<artifactId>(?:pitest-maven|pitest-entry|pitest)</artifactId>\s*<version>)[^<$]+(</version>)"""), v))
            }
            // StrykerJS plugins are released in lockstep with core: a caret range would install the newest 10.x.
            expected["@stryker-mutator/core"]?.let { v ->
                add(Triple("package.json", Regex("""("@stryker-mutator/[a-z0-9-]+"\s*:\s*")[^"]+(")"""), v))
            }
            expected["dotnet-stryker"]?.let { v ->
                add(Triple(".config/dotnet-tools.json", Regex("""("dotnet-stryker":\s*\{\s*"version":\s*")[^"]+(")"""), v))
            }
        }
        return pins.mapNotNull { (name, pattern, version) ->
            val file = project.resolve(name)
            if (!Files.isRegularFile(file)) return@mapNotNull null
            val text = Files.readString(file)
            val pinned = pattern.replace(text) { it.groupValues[1] + version + it.groupValues[2] }
            if (pinned == text) null else file.also { Files.writeString(it, pinned) }
        }.distinct()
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
        val model = ConfigJson.mapper.createObjectNode().put("configVersion", ConfigVersionGuard.CURRENT).put("protocolVersion", 1)
            .also { it.putArray("workspaces").add(workspace) }
        return generated(model)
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

    /**
     * A committed workspace value equal to its built-in default (`workspace-defaults.json`, at any
     * depth), or a machine path: one the loader rejects ([ConfigLayers.layerErrors]) or one embedded in an
     * adapter argv element that the generator refuses (`--x=C:\y`, `~/bin`).
     *
     * Scope: built-in defaults only. A value equal to a descriptor template default is not flagged,
     * since the committed file must carry it to stay complete without the plugin. Negative cases:
     * WizardFixturesTest "absence check flags a default nested two levels down" and "absence check
     * flags a machine path embedded in an adapter argv element".
     */
    fun absenceViolations(committed: JsonNode): List<String> {
        val defaults = committed.path("workspaces").flatMapIndexed { i, w -> defaultsIn(w, BuiltInDefaults.tree, "/workspaces/$i") }
        val argv = committed.path("workspaces").flatMapIndexed { i, w ->
            ConfigGenerator.argvMachinePaths(w).map { (key, element) -> "/workspaces/$i/${key.replace('.', '/')}" to element }
        }
        val argvPointers = argv.map { it.first }.toSet()
        val paths = ConfigLayers.layerErrors(LayerSource.COMMITTED, committed).filter { it.message.startsWith("Absolute path") }
            .filter { error -> argvPointers.none { error.pointer.startsWith("$it/") } }
            .map { "${it.pointer}: ${it.message}" }
        return defaults + paths + argv.map { (pointer, element) -> "$pointer: machine path \"$element\" in an adapter argv" }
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
