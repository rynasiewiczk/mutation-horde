package pl.rynasiewicz.mutationtesting.wizard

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
import pl.rynasiewicz.mutationtesting.wizard.EquivalenceNormalisation.EXTRACTED
import pl.rynasiewicz.mutationtesting.wizard.EquivalenceNormalisation.SOURCE_TREE
import java.nio.file.Files
import java.nio.file.Path

/**
 * The wizard, run with default answers on a copy of `mobile/app`, writes a config equal to the
 * hand-written one, lined up by [EquivalenceNormalisation]: this repo keeps pointing at its
 * source-tree adapter, and `prompts`, `output.noisePatterns` and the `--history` pair are hand
 * additions the wizard does not ask for.
 */
class WizardEquivalenceTest {
    @TempDir
    lateinit var scratch: Path

    /** `mobile/app`, passed by the Gradle test tasks so the test does not depend on its working directory. */
    private val app: Path = Path.of(
        checkNotNull(System.getProperty(APP_DIR_PROPERTY)) { "system property $APP_DIR_PROPERTY not set by the test task" },
    ).toAbsolutePath().normalize()

    /** The hand-written `defaults.jobs`; the wizard prefills it from the core count, so the answer is given. */
    private val cores = 8

    private fun merged(committed: JsonNode, local: JsonNode?): ObjectNode =
        ConfigMerge.merge(BuiltInDefaults.tree, listOfNotNull(committed, local)) as ObjectNode

    private fun read(file: Path): JsonNode? = file.takeIf(Files::isRegularFile)?.let { ConfigJson.read(Files.readString(it)) }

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
        val handWritten = merged(read(app.resolve(ConfigFiles.COMMITTED))!!, read(app.resolve(ConfigFiles.LOCAL)))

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
    fun `the adapter path is mapped in windows and unix argv overrides too`() {
        val hand = json("""{"workspaces":[{"adapter":{"windows":{"run":["dart.bat","$SOURCE_TREE/bin/adapter.dart"]},"unix":{"describe":["$SOURCE_TREE/d"]}}}]}""")
        val gen = json("""{"workspaces":[{"adapter":{"windows":{"run":["dart.bat","$EXTRACTED/bin/adapter.dart"]},"unix":{"describe":["$EXTRACTED/d"]}}}]}""")

        assertEquals(emptyList<String>(), compare(hand, gen))
    }

    @Test
    fun `the adapter path is mapped only inside adapter argvs`() {
        val hand = json("""{"workspaces":[{"storage":{"reports":"$SOURCE_TREE/r"},"adapter":{"events":"$SOURCE_TREE"}}]}""")
        val gen = json("""{"workspaces":[{"storage":{"reports":"$EXTRACTED/r"},"adapter":{"events":"$EXTRACTED"}}]}""")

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
        val model = ConfigJson.mapper.createObjectNode().put("configVersion", 1).put("protocolVersion", 1)
            .also { it.putArray("workspaces").add(full) }
        return ConfigGenerator.generate(model)
    }

    private companion object {
        const val APP_DIR_PROPERTY = "mutation.appDir"
    }
}
