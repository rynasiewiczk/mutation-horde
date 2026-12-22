package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.BuiltInDefaults
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigMerge
import pl.rynasiewicz.mutationtesting.config.ConfigVersionGuard
import java.nio.file.Files
import java.nio.file.Path

/**
 * The wizard, run with default answers on a copy of the `validation/dart` fixture, writes the fixture's
 * hand-written config: `.mutation-controller.json` as committed and `wizard-local.json` as the local file.
 * The only reconciliation is `configVersion`: the checked-in file may be older and migrates in memory with
 * identical content (ADR 0006).
 */
class WizardEquivalenceTest {
    @TempDir
    lateinit var scratch: Path

    /** `validation/dart`, passed by the Gradle test task so the test does not depend on its working directory. */
    private val fixture: Path = Path.of(
        checkNotNull(System.getProperty(FIXTURE_DIR_PROPERTY)) { "system property $FIXTURE_DIR_PROPERTY not set by the test task" },
    ).toAbsolutePath().normalize()

    /** The wizard names the workspace after its folder; the fixture's folder is `dart`, its workspace `shop`. */
    private val workspaceName = "shop"

    /** `wizard-local.json` holds `jobs: 1`, what the wizard prefills for this core count. */
    private val cores = WizardFixtures.CORES

    private fun read(file: Path): ObjectNode = ConfigJson.read(Files.readString(file)) as ObjectNode

    private fun current(config: ObjectNode): ObjectNode = config.deepCopy().put("configVersion", ConfigVersionGuard.CURRENT)

    @Test
    fun `the wizard reproduces the fixture's committed and local config`() {
        val copy = Files.createDirectories(scratch.resolve(workspaceName))
        Files.copy(fixture.resolve("pubspec.yaml"), copy.resolve("pubspec.yaml"))

        val generated = generate(copy)

        assertEquals(emptyList<String>(), WizardFixtures.diff(current(read(fixture.resolve(ConfigFiles.COMMITTED))), generated.committed), "committed")
        assertEquals(emptyList<String>(), WizardFixtures.diff(current(read(fixture.resolve("wizard-local.json"))), generated.local), "local")
    }

    @Test
    fun `the wizard reads only pubspec yaml - a copy with lib and test generates the same config`() {
        val bare = Files.createDirectories(scratch.resolve("bare").resolve(workspaceName))
        Files.copy(fixture.resolve("pubspec.yaml"), bare.resolve("pubspec.yaml"))
        val full = Files.createDirectories(scratch.resolve("full").resolve(workspaceName))
        Files.copy(fixture.resolve("pubspec.yaml"), full.resolve("pubspec.yaml"))
        copyTree(fixture.resolve("lib"), full.resolve("lib"))
        copyTree(fixture.resolve("test"), full.resolve("test"))

        val fromBare = generate(bare)
        val fromFull = generate(full)

        assertEquals(fromBare.committed, fromFull.committed)
        assertEquals(fromBare.local, fromFull.local)
    }

    @Test
    fun `the fixture's committed config holds no built-in default and no machine path`() {
        assertEquals(emptyList<String>(), WizardFixtures.absenceViolations(read(fixture.resolve(ConfigFiles.COMMITTED))))
    }

    private fun copyTree(from: Path, to: Path) {
        Files.walk(from).use { paths ->
            paths.forEach { src ->
                val dst = to.resolve(from.relativize(src).toString())
                if (Files.isDirectory(src)) Files.createDirectories(dst) else Files.copy(src, dst)
            }
        }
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
        const val FIXTURE_DIR_PROPERTY = "mutation.dartFixtureDir"
    }
}
