package pl.rynasiewicz.mutationtesting.integration

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.waitForIndicators
import com.intellij.ide.starter.driver.engine.runIdeWithDriver
import com.intellij.ide.starter.ide.IdeProductProvider
import com.intellij.ide.starter.models.TestCase
import com.intellij.ide.starter.plugins.PluginConfigurator
import com.intellij.ide.starter.project.LocalProjectInfo
import com.intellij.ide.starter.runner.Starter
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@Remote("javax.swing.AbstractButton")
interface AbstractButtonRef {
    fun doClick()
}

/**
 * Clicks [button] through Swing on the EDT instead of a screen-coordinate mouse click: the test IDE's window is not
 * guaranteed to be in front of a developer's own windows, and a Robot click lands wherever the pixel is.
 */
fun Driver.click(button: UiComponent) {
    val ref = cast(button.component, AbstractButtonRef::class)
    withContext(OnDispatcher.EDT) { ref.doClick() }
}

/** Starts the IDE with the built zip on [project] and runs [block] against it; the IDE is closed afterwards. */
object IdeScenario {
    fun run(name: String, project: Path, block: Driver.() -> Unit) {
        val zip = Path.of(requireNotNull(System.getProperty("path.to.build.plugin")) { "path.to.build.plugin not set" })
        check(Files.isRegularFile(zip)) { "built plugin zip missing: $zip" }
        val ideVersion = requireNotNull(System.getProperty("ide.test.version")) { "ide.test.version not set" }
        val context = Starter.newContext(
            name,
            TestCase(IdeProductProvider.IU.copy(version = ideVersion, buildNumber = "", buildType = "release"), LocalProjectInfo(project)),
        )
        PluginConfigurator(context).installPluginFromPath(zip)
        context.addProjectToTrustedLocations(project)
        context.runIdeWithDriver(runTimeout = 15.minutes).useDriverAndCloseIde {
            waitForIndicators(5.minutes)
            block()
        }
    }

    /** Polls [condition] until it holds; a failure names [what] and the last value seen by [describe]. */
    fun eventually(what: String, timeout: Duration = 60.seconds, describe: () -> String = { "" }, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeout.inWholeNanoseconds
        var last: Throwable? = null
        while (System.nanoTime() < deadline) {
            try {
                if (condition()) return
            } catch (e: Exception) {
                last = e
            }
            Thread.sleep(500)
        }
        throw AssertionError("timed out waiting for $what. ${describe()} ${last?.let { "last error: $it" }.orEmpty()}")
    }
}
