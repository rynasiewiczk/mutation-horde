package pl.rynasiewicz.mutationtesting.integration

import com.intellij.ide.starter.ide.IDETestContext
import com.intellij.ide.starter.ide.IdeProductProvider
import com.intellij.ide.starter.ide.installer.ExistingIdeInstaller
import com.intellij.ide.starter.models.TestCase
import com.intellij.ide.starter.project.LocalProjectInfo
import com.intellij.ide.starter.runner.Starter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * The IDE a scenario starts (ADR 0007), as `ui/build.gradle.kts` selects it: IntelliJ IDEA at the plugin's platform
 * version or `-PtestUiIdeVersion`; with the local-only `-PintegrationIde=WS|RD`, WebStorm or Rider on the developer's
 * own licence (`MUTATION_IT_LICENSE`) and, when `-PintegrationIdePath` names one, their installed IDE.
 */
object IntegrationIde {
    /** The licence key file name each local-only product reads from its config directory. */
    private val keyFiles = mapOf("WS" to "webstorm.key", "RD" to "rider.key")

    val product: String get() = System.getProperty("integration.ide") ?: "IU"

    val version: String
        get() = System.getProperty("integration.ide.version") ?: requireNotNull(System.getProperty("ide.test.version")) { "ide.test.version not set" }

    /** A fresh Starter context on [project] for the selected IDE, with the licence in place for a local-only product. */
    fun newContext(name: String, project: Path): IDETestContext {
        val code = product
        val base = when (code) {
            "IU" -> IdeProductProvider.IU
            "WS" -> IdeProductProvider.WS
            "RD" -> IdeProductProvider.RD
            else -> error("integration.ide=$code: expected IU, WS or RD")
        }
        val release = base.copy(version = version, buildNumber = "", buildType = "release")
        val info = System.getProperty("integration.ide.path")?.let { installed -> release.copy(getInstaller = { ExistingIdeInstaller(Path.of(installed)) }) } ?: release
        val context = Starter.newContext(name, TestCase(info, LocalProjectInfo(project)))
        // Trusted under both spellings: a Windows runner's temp path is an 8.3 short name (RUNNER~1), and IDEA 2026.3
        // matches the trusted location against the long path, so with the short one alone it asks "Trust and Open Project"
        // in a modal that blocks the driver (CI run 51196510782).
        setOf(project, project.toRealPath()).forEach { context.addProjectToTrustedLocations(it) }
        keyFiles[code]?.let { key ->
            // checkIntegrationIde has already named a missing licence; the key itself is copied, never read or printed.
            val licence = Path.of(requireNotNull(System.getenv("MUTATION_IT_LICENSE")) { "MUTATION_IT_LICENSE not set" })
            Files.createDirectories(context.paths.configDir)
            Files.copy(licence, context.paths.configDir.resolve(key), StandardCopyOption.REPLACE_EXISTING)
        }
        return context
    }

    /** Removes the licence copy [newContext] put into [context]'s config directory, so no copy outlives the run. */
    fun removeLicence(context: IDETestContext) {
        keyFiles.values.forEach { Files.deleteIfExists(context.paths.configDir.resolve(it)) }
    }
}
