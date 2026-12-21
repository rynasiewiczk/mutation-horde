package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.config.ConfigVersionGuard
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.BuiltInDefaults
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigMerge
import java.nio.file.Files
import java.nio.file.Path

/**
 * The wizard, run with default answers on a copy of `mobile/app`, writes a config equal to the
 * hand-written one, lined up by [EquivalenceNormalisation]: this repo points at its
 * extracted adapter (`.mutation/adapters`), only its `app` workspace is compared (the others are
 * validation fixtures for other adapters), and `prompts`, `output.noisePatterns` and the `--history` pair are hand
 * additions the wizard does not ask for.
 */
class WizardEquivalenceTest {
    @TempDir
    lateinit var scratch: Path

    /** `mobile/app`, passed by the Gradle test tasks so the test does not depend on its working directory. */
    private val app: Path = Path.of(
        checkNotNull(System.getProperty(APP_DIR_PROPERTY)) { "system property $APP_DIR_PROPERTY not set by the test task" },
    ).toAbsolutePath().normalize()

    @org.junit.jupiter.api.BeforeEach
    fun onlyInTheMonorepo() = org.junit.jupiter.api.Assumptions.assumeTrue(Files.exists(app.resolve("pubspec.yaml")), "mobile/app is not part of this repository")

    /** The hand-written `defaults.jobs`; the wizard prefills it from the core count, so the answer is given. */
    private val cores = 8

    private fun merged(committed: JsonNode, local: JsonNode?): ObjectNode =
        ConfigMerge.merge(BuiltInDefaults.tree, listOfNotNull(committed, local)) as ObjectNode

    private fun read(file: Path): JsonNode? = file.takeIf(Files::isRegularFile)?.let { ConfigJson.read(Files.readString(it)) }

    /** [config] reduced to its `app` workspace, the one the wizard's dart_mutant proposal corresponds to. */
    private fun appWorkspaceOnly(config: ObjectNode): ObjectNode {
        val app = config["workspaces"].single { it["name"].asText() == "app" }
        return config.deepCopy().also { it.putArray("workspaces").add(app) }
    }

    private fun json(text: String) = ConfigJson.read(text) as ObjectNode

    /** Both sides normalised and naming reconciled, then diffed. */
    private fun compare(handWritten: JsonNode, generated: JsonNode): List<String> {
        val expected = EquivalenceNormalisation.handWritten(handWritten)
        val actual = EquivalenceNormalisation.generated(generated)
        EquivalenceNormalisation.reconcileNaming(expected, actual)
        return WizardFixtures.diff(expected, actual)
    }

    @Test
    fun `the wizard reproduces this repo's config`() {
        val copy = Files.createDirectories(scratch.resolve(app.fileName.toString()))
        Files.copy(app.resolve("pubspec.yaml"), copy.resolve("pubspec.yaml"))
        val generated = generate(copy)
        // Committed file only: the gitignored local file holds machine-specific values such as jobs.
        val handWritten = appWorkspaceOnly(merged(read(app.resolve(ConfigFiles.COMMITTED))!!, null))
        (handWritten["workspaces"][0]["defaults"] as ObjectNode).put("jobs", ConfigGenerator.defaultJobs(cores))
        // The repo's run command adds --history <path>, which the wizard does not generate.
        (handWritten["workspaces"][0]["adapter"]["run"] as com.fasterxml.jackson.databind.node.ArrayNode).let { run ->
            val at = (0 until run.size()).first { run[it].asText() == "--history" }
            repeat(2) { run.remove(at) }
        }
        // The checked-in file may be an older configVersion: it migrates in memory with identical content (ADR 0033).
        (handWritten as ObjectNode).put("configVersion", ConfigVersionGuard.CURRENT)

        assertEquals("dart-flat", generated.committed["workspaces"][0]["tests"]["preset"].asText())
        assertEquals(emptyList<String>(), compare(handWritten, merged(generated.committed, generated.local)))
    }

    @Test
    fun `the wizard reads only pubspec yaml - a copy with lib and test generates the same config`() {
        val bare = Files.createDirectories(scratch.resolve("bare").resolve(app.fileName.toString()))
        Files.copy(app.resolve("pubspec.yaml"), bare.resolve("pubspec.yaml"))
        val full = Files.createDirectories(scratch.resolve("full").resolve(app.fileName.toString()))
        Files.copy(app.resolve("pubspec.yaml"), full.resolve("pubspec.yaml"))
        copyTree(app.resolve("lib"), full.resolve("lib"))
        copyTree(app.resolve("test"), full.resolve("test"))

        val fromBare = generate(bare)
        val fromFull = generate(full)

        assertEquals(fromBare.committed, fromFull.committed)
        assertEquals(fromBare.local, fromFull.local)
    }

    private fun copyTree(from: Path, to: Path) {
        Files.walk(from).use { paths ->
            paths.forEach { src ->
                val dst = to.resolve(from.relativize(src).toString())
                if (Files.isDirectory(src)) Files.createDirectories(dst) else Files.copy(src, dst)
            }
        }
    }

    @Test
    fun `this repo's committed config holds no built-in default and no machine path`() {
        val committed = EquivalenceNormalisation.handWritten(read(app.resolve(ConfigFiles.COMMITTED))!!)

        assertEquals(emptyList<String>(), WizardFixtures.absenceViolations(committed))
    }

    @Test
    fun `two different presets are a difference, not resolved away`() {
        val hand = json("""{"workspaces":[{"tests":{"preset":"dart"}}]}""")
        val gen = json("""{"workspaces":[{"tests":{"preset":"dart-flat"}}]}""")

        assertEquals(listOf("/workspaces/0/tests/preset: expected \"dart\", got \"dart-flat\""), compare(hand, gen))
    }

    @Test
    fun `a preset resolving to different naming is a difference`() {
        val hand = json("""{"workspaces":[{"tests":{"naming":["{name}_spec.{ext}"]}}]}""")
        val gen = json("""{"workspaces":[{"tests":{"preset":"dart-flat"}}]}""")

        val diff = compare(hand, gen)

        assertTrue(diff.single().startsWith("/workspaces/0/tests/naming/0"), diff.toString())
    }

    @Test
    fun `history is dropped only with the hand-written value`() {
        val gen = json("""{"workspaces":[{"adapter":{"run":["a"]}}]}""")

        assertEquals(emptyList<String>(), compare(json("""{"workspaces":[{"adapter":{"run":["a","--history","tool/mutation/HISTORY.md"]}}]}"""), gen))
        assertEquals(2, compare(json("""{"workspaces":[{"adapter":{"run":["a","--history","elsewhere.md"]}}]}"""), gen).size)
    }

    @Test
    fun `history in the generated config is a difference`() {
        val hand = json("""{"workspaces":[{"adapter":{"run":["a"]}}]}""")
        val gen = json("""{"workspaces":[{"adapter":{"run":["a","--history","tool/mutation/HISTORY.md"]}}]}""")

        assertEquals(2, compare(hand, gen).size)
    }

    @Test
    fun `hand additions in the generated config are not dropped`() {
        val hand = json("""{"workspaces":[{}]}""")
        val gen = json("""{"workspaces":[{"prompts":{"survivors":"x"},"output":{"noisePatterns":["y"]}}]}""")

        assertEquals(2, compare(hand, gen).size)
    }

    private fun generate(project: Path): GeneratedConfig {
        val descriptors = AdapterDescriptors.bundled()
        val proposal = WorkspaceDetection.detect(project, descriptors, project).proposals.single { it.checked }
        val answers = DescriptorWorkspace.defaultAnswers(proposal.descriptor, project.resolve(proposal.root))
        val workspace = DescriptorWorkspace.generate(proposal.descriptor, proposal.name, proposal.root, answers)
        val wrapper = ConfigJson.mapper.createObjectNode().also { it.putArray("workspaces").add(workspace) }
        val full = ConfigMerge.merge(BuiltInDefaults.tree, listOf(wrapper))["workspaces"][0] as ObjectNode
        full.with("defaults").put("jobs", ConfigGenerator.defaultJobs(cores))
        val model = ConfigJson.mapper.createObjectNode().put("configVersion", ConfigVersionGuard.CURRENT).put("protocolVersion", 1)
            .also { it.putArray("workspaces").add(full) }
        return generated(model)
    }

    private companion object {
        const val APP_DIR_PROPERTY = "mutation.appDir"
    }
}
