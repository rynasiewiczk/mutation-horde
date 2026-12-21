package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import java.nio.file.Files
import java.nio.file.Path

/** A re-run proposes from detection only; workspaces already in the config are not seeded as rows. */
class WizardRerunTest {
    @TempDir
    lateinit var project: Path

    @Test
    fun `unchecking a configured workspace that was not detected warns that it is removed`() {
        Files.createDirectories(project.resolve("lib"))
        Files.writeString(project.resolve("pubspec.yaml"), "name: demo\n")
        Files.writeString(
            project.resolve(ConfigFiles.COMMITTED),
            """{"configVersion": 1, "workspaces": [{"name": "gone", "root": "vanished"}]}""",
        )
        val flow = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 8)

        assertTrue(flow.rows.any { it.name == "gone" && it.checked }, "kept by default: ${flow.rows.map { it.name }}")
        flow.setChecked(flow.rows.single { it.name == "gone" }, false)
        flow.next()
        flow.next()
        flow.next()

        val preview = assertInstanceOf(RegenerateDiff.Result.Preview::class.java, flow.preview)
        assertTrue(preview.warnings.any { "'gone'" in it && "removed" in it }, preview.warnings.toString())
    }
}
