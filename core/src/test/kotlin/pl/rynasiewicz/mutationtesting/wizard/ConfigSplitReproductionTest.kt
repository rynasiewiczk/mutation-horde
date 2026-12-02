package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.BuiltInDefaults
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.ConfigMerge
import java.nio.file.Files
import java.nio.file.Path

/** The two suspected FR4 bugs, reproduced through the public wizard API (see the track's spec, FR4). */
class ConfigSplitReproductionTest {
    @TempDir
    lateinit var project: Path

    private val dart = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }

    @Test
    fun `a generated config with an absolute path in an array loads without error`() {
        val answers = dart.questions.associate { it.id to "x" } + DescriptorWorkspace.defaultAnswers(dart, project)
        val wrapper = ConfigJson.mapper.createObjectNode().also { it.putArray("workspaces").add(DescriptorWorkspace.generate(dart, "app", ".", answers)) }
        val workspace = ConfigMerge.merge(BuiltInDefaults.tree, listOf(wrapper))["workspaces"][0] as ObjectNode
        workspace.with("sources").putArray("include").add("/build/**")
        val model = ConfigJson.mapper.createObjectNode().put("configVersion", 1).put("protocolVersion", 1).also { it.putArray("workspaces").add(workspace) }

        val config = generated(model)
        Files.writeString(project.resolve(ConfigFiles.COMMITTED), config.committed.toString())
        Files.writeString(project.resolve(ConfigFiles.LOCAL), config.local.toString())

        assertEquals(emptyList<Any>(), ConfigLoader.load(project, emptyList()).errors)
    }

    @Test
    fun `a wizard re-run over a local file holding timeout and sample keeps both`() {
        Files.createDirectories(project.resolve("lib"))
        Files.writeString(project.resolve("pubspec.yaml"), "name: demo\n")
        val first = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 4)
        val name = first.rows.single().name
        Files.writeString(
            project.resolve(ConfigFiles.LOCAL),
            """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"$name","defaults":{"timeout":77,"sample":5}}]}""",
        )

        val flow = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 4)
        repeat(3) { flow.next() }
        flow.finish()

        val defaults = ConfigJson.read(Files.readString(project.resolve(ConfigFiles.LOCAL)))["workspaces"][0]["defaults"]
        assertEquals(77, defaults["timeout"].asInt(), defaults.toString())
        assertEquals(5, defaults["sample"].asInt(), defaults.toString())
    }
}
