package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.BuiltInDefaults
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigMerge
import pl.rynasiewicz.mutationtesting.config.NamingPresets
import pl.rynasiewicz.mutationtesting.config.TestFiles
import java.nio.file.Files
import java.nio.file.Path

/**
 * The wizard, run with default answers on a copy of `mobile/app`, writes a config equal to the
 * hand-written one. This repo keeps pointing at its source-tree adapter, so the extracted adapter
 * path is normalised; `prompts`, `output.noisePatterns` and the `--history` pair are hand additions
 * the wizard does not ask for. Test naming is compared resolved, preset against explicit `naming`.
 */
class WizardEquivalenceTest {
    @TempDir
    lateinit var scratch: Path

    private val app: Path = Path.of("../../..").toAbsolutePath().normalize()

    /** The hand-written `defaults.jobs`; the wizard prefills it from the core count, so the answer is given. */
    private val cores = 8

    private fun merged(committed: JsonNode, local: JsonNode?): ObjectNode =
        ConfigMerge.merge(BuiltInDefaults.tree, listOfNotNull(committed, local)) as ObjectNode

    private fun read(file: Path): JsonNode? = file.takeIf(Files::isRegularFile)?.let { ConfigJson.read(Files.readString(it)) }

    @Test
    fun `the wizard reproduces this repo's config`() {
        val copy = Files.createDirectories(scratch.resolve(app.fileName.toString()))
        Files.copy(app.resolve("pubspec.yaml"), copy.resolve("pubspec.yaml"))
        val generated = generate(copy)

        val expected = normalise(merged(read(app.resolve(ConfigFiles.COMMITTED))!!, read(app.resolve(ConfigFiles.LOCAL))))
        val actual = normalise(merged(generated.committed, generated.local))

        assertEquals(emptyList<String>(), WizardFixtures.diff(expected, actual))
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

    /** Drops the documented exclusions, maps the extracted adapter to the source tree, resolves naming. */
    private fun normalise(config: ObjectNode): ObjectNode {
        val out = replaceText(config) { it.replace(EXTRACTED, SOURCE_TREE) } as ObjectNode
        for (workspace in out["workspaces"]) {
            workspace as ObjectNode
            workspace.remove("prompts")
            (workspace["output"] as? ObjectNode)?.let { output ->
                output.remove("noisePatterns")
                if (output.isEmpty) workspace.remove("output")
            }
            (workspace["adapter"]?.get("run") as? ArrayNode)?.let { run ->
                val i = run.indexOfFirst { it.asText() == "--history" }
                if (i >= 0) repeat(2) { run.remove(i) }
            }
            (workspace["tests"] as? ObjectNode)?.let { tests ->
                val resolved = NamingPresets.naming(ConfigJson.mapper.treeToValue(tests, TestFiles::class.java))
                tests.remove("preset")
                tests.set<JsonNode>("naming", ConfigJson.mapper.valueToTree(resolved))
            }
        }
        return out
    }

    private fun replaceText(node: JsonNode, f: (String) -> String): JsonNode = when (node) {
        is TextNode -> TextNode(f(node.asText()))
        is ObjectNode -> node.objectNode().also { out -> node.properties().forEach { (k, v) -> out.set<JsonNode>(k, replaceText(v, f)) } }
        is ArrayNode -> node.arrayNode().also { out -> node.forEach { out.add(replaceText(it, f)) } }
        else -> node
    }

    private companion object {
        const val EXTRACTED = "\${workspaceRoot}/.mutation/adapters/dart_mutant"
        const val SOURCE_TREE = "tool/mutation/adapters/dart_mutant"
    }
}
