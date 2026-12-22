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
        val ideVersion = requireNotNull(System.getProperty("ide.test.version")) { "ide.test.version not set" }

        val project = FixtureCopy.empty("smoke")
        assertTrue(' ' in project.toString(), "fixture path must hold a space: $project")
        val context = Starter.newContext(
            "plugin-loads",
            TestCase(IdeProductProvider.IU.copy(version = ideVersion, buildNumber = "", buildType = "release"), LocalProjectInfo(project)),
        )
        PluginConfigurator(context).installPluginFromPath(zip)
        context.addProjectToTrustedLocations(project)
        // The plugin comes from the zip only: the context's plugins dir holds the unpacked distribution.
        assertTrue(
            Files.list(context.paths.pluginsDir).use { dirs -> dirs.anyMatch { Files.isDirectory(it.resolve("lib")) } },
            "built zip not unpacked into ${context.paths.pluginsDir}",
        )

        context.runIdeWithDriver(runTimeout = 10.minutes).useDriverAndCloseIde {
            waitForIndicators(5.minutes)
            val plugin = requireNotNull(getPlugin(PLUGIN_ID)) { "plugin $PLUGIN_ID is not loaded" }
            assertTrue(plugin.isEnabled(), "plugin $PLUGIN_ID is not enabled")
            assertEquals(zipPluginVersion(zip), plugin.getVersion())
            // Tool window state is Swing model state: show and read it on the EDT.
            val visible = withContext(OnDispatcher.EDT) {
                val window = getToolWindow(TOOL_WINDOW)
                window.show()
                window.isVisible()
            }
            assertTrue(false, "deliberate failure: CI log-upload check (throwaway branch)")
        }
        // Kept on failure for the log and screenshots; removed once the scenario has passed.
        FixtureCopy.delete(project)
    }

    private fun zipPluginVersion(zip: Path): String =
        ZipFile(zip.toFile()).use { z ->
            val entry = requireNotNull(z.entries().asSequence().firstOrNull { it.name.matches(Regex("[^/]+/lib/ui-.*\\.jar")) }) {
                "no lib/ui-*.jar in $zip"
            }
            val tmp = Files.createTempFile("plugin-jar", ".jar")
            try {
                z.getInputStream(entry).use { Files.copy(it, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
                ZipFile(tmp.toFile()).use { j ->
                    val descriptor = requireNotNull(j.getEntry("META-INF/plugin.xml")) { "no META-INF/plugin.xml in ${entry.name} of $zip" }
                    val xml = j.getInputStream(descriptor).bufferedReader().readText()
                    requireNotNull(Regex("<version>([^<]+)</version>").find(xml)) { "no <version> in plugin.xml of $zip" }.groupValues[1]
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
