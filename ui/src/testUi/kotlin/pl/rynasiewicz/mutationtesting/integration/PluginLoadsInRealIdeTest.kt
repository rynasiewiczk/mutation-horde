package pl.rynasiewicz.mutationtesting.integration

import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.sdk.getPlugin
import com.intellij.driver.sdk.getToolWindow
import com.intellij.driver.sdk.waitForIndicators
import kotlin.time.Duration.Companion.minutes
import com.intellij.ide.starter.driver.engine.runIdeWithDriver
import com.intellij.ide.starter.ide.IdeProductProvider
import com.intellij.ide.starter.models.TestCase
import com.intellij.ide.starter.plugins.PluginConfigurator
import com.intellij.ide.starter.project.LocalProjectInfo
import com.intellij.ide.starter.runner.Starter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

class PluginLoadsInRealIdeTest {
    @Test
    fun `plugin loads from the built zip and the Mutation Explorer tool window exists`() {
        val zip = Path.of(requireNotNull(System.getProperty("path.to.build.plugin")) { "path.to.build.plugin not set" })
        assertTrue(Files.isRegularFile(zip), "built plugin zip missing: $zip")
        val ideVersion = requireNotNull(System.getProperty("integration.ide.version"))

        val project = FixtureCopy.empty("smoke")
        val context = Starter.newContext(
            "plugin-loads",
            TestCase(IdeProductProvider.IU.copy(version = ideVersion, buildNumber = "", buildType = "release"), LocalProjectInfo(project)),
        )
        PluginConfigurator(context).installPluginFromPath(zip)
        context.addProjectToTrustedLocations(project)

        context.runIdeWithDriver().useDriverAndCloseIde {
            waitForIndicators(5.minutes)
            val plugin = requireNotNull(getPlugin(PLUGIN_ID)) { "plugin $PLUGIN_ID is not loaded" }
            assertTrue(plugin.isEnabled(), "plugin $PLUGIN_ID is not enabled")
            assertEquals(zipPluginVersion(zip), plugin.getVersion())
            // Tool window state is Swing model state: read it on the EDT.
            val visible = withReadAction(OnDispatcher.EDT) {
                val window = getToolWindow(TOOL_WINDOW)
                window.show()
                window.isVisible()
            }
            assertTrue(visible, "tool window $TOOL_WINDOW is not visible")
        }
    }

    private fun zipPluginVersion(zip: Path): String =
        ZipFile(zip.toFile()).use { z ->
            val jar = z.entries().asSequence().first { it.name.matches(Regex("[^/]+/lib/ui-.*\\.jar")) }
            val tmp = Files.createTempFile("plugin-jar", ".jar")
            try {
                z.getInputStream(jar).use { Files.copy(it, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
                ZipFile(tmp.toFile()).use { j ->
                    val xml = j.getInputStream(j.getEntry("META-INF/plugin.xml")).bufferedReader().readText()
                    Regex("<version>([^<]+)</version>").find(xml)!!.groupValues[1]
                }
            } finally {
                Files.deleteIfExists(tmp)
            }
        }

    private companion object {
        const val PLUGIN_ID = "pl.rynasiewicz.mutationtestrunner"
        const val TOOL_WINDOW = "Mutation Explorer"
    }
}
