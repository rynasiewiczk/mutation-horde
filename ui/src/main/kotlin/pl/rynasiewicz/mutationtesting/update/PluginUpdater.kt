package pl.rynasiewicz.mutationtesting.update

import com.intellij.ide.plugins.PluginInstaller
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import pl.rynasiewicz.mutationtesting.settings.MutationAppSettings
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

private const val PLUGIN_ID = "pl.rynasiewicz.mutationtesting"

/** The version of this plugin as loaded by the IDE; null if its descriptor is not found. */
fun installedVersion(): String? = PluginManagerCore.getPlugin(PluginId.getId(PLUGIN_ID))?.version

/**
 * Reinstalls this plugin from its zip and offers a restart. The IDE does not record which zip
 * a plugin came from, so the zip is the *Plugin zip* setting, or else the newest build output.
 */
fun updatePlugin(project: Project, appRoot: Path) =
    installPlugin(project, pluginZipSource(MutationAppSettings.getInstance().state.pluginZip, appRoot))

/** Installs [source], a zip or a folder to take the newest zip from, and offers a restart. */
fun installPlugin(project: Project, source: Path) {
    val zip = when {
        source.isDirectory() -> newestPluginZip(source.listDirectoryEntries().map { it.name })?.let(source::resolve)
        Files.isRegularFile(source) -> source
        else -> null
    }
    if (zip == null) {
        Messages.showErrorDialog(project, "No plugin zip at $source. Run ./gradlew buildPlugin or set Plugin zip in the settings.", "Update Plugin")
        return
    }
    try {
        // The zip holds this same plugin, so the installed descriptor names it; its path is what gets replaced.
        val installed = PluginManagerCore.getPlugin(PluginId.getId(PLUGIN_ID)) ?: error("plugin $PLUGIN_ID is not loaded")
        PluginInstaller.installAfterRestart(installed, zip, installed.pluginPath, false)
    } catch (e: Exception) {
        Messages.showErrorDialog(project, "Could not install $zip: ${e.message}", "Update Plugin")
        return
    }
    val restart = Messages.showYesNoDialog(
        project, "Installed ${zip.name}. It takes effect after a restart. Restart now?", "Update Plugin",
        "Restart", "Later", Messages.getQuestionIcon(),
    )
    if (restart == Messages.YES) ApplicationManager.getApplication().restart()
}
