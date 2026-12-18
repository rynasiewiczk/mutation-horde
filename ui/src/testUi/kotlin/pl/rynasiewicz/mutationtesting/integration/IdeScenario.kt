package pl.rynasiewicz.mutationtesting.integration

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.elements.button
import com.intellij.driver.sdk.ui.components.elements.dialog
import com.intellij.driver.sdk.ui.ui
import com.intellij.driver.sdk.waitForIndicators
import com.intellij.ide.starter.driver.engine.runIdeWithDriver
import com.intellij.ide.starter.ide.IdeProductProvider
import com.intellij.ide.starter.models.TestCase
import com.intellij.ide.starter.plugins.PluginConfigurator
import com.intellij.ide.starter.project.LocalProjectInfo
import com.intellij.ide.starter.runner.Starter
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread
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

/**
 * The test IDE has a fresh profile, so it is a new trial and shows JetBrains' "Tell us about your experience" survey a
 * minute or so into a session. That modal blocks every later driver call (a 600 s wizard wait timed out on it), and no
 * system property switches it off, so a watcher dismisses it with "No, Thanks". Interrupt the returned thread to stop it.
 */
private fun Driver.dismissFeedbackSurvey(): Thread = thread(isDaemon = true, name = "feedback-survey-watcher") {
    while (!Thread.currentThread().isInterrupted) {
        runCatching {
            val survey = ui.dialog("//div[@title='Feedback']")
            if (survey.present()) click(survey.button("No, Thanks"))
        }
        try {
            Thread.sleep(2000)
        } catch (_: InterruptedException) {
            return@thread
        }
    }
}

enum class IndicatorWait { Strict, Lenient }

/** One test context (config, system and plugin directories) that the IDE can be started on again and again. */
class IdeSessions(private val context: com.intellij.ide.starter.ide.IDETestContext) {
    /** Starts the IDE on the context, runs [block] against it and closes it; the next [start] finds the first one's state. */
    fun start(settle: IndicatorWait = IndicatorWait.Strict, block: Driver.() -> Unit) {
        context.runIdeWithDriver(runTimeout = 15.minutes).useDriverAndCloseIde {
            val survey = dismissFeedbackSurvey()
            try {
                when (settle) {
                    IndicatorWait.Strict -> waitForIndicators(5.minutes)
                    // The restarted IDE finishes its progress tasks within seconds (idea.log) but the driver's own indicator wait never returns on it.
                    IndicatorWait.Lenient -> runCatching { waitForIndicators(30.seconds) }
                }
                block()
            } finally {
                survey.interrupt()
            }
        }
    }
}

/** Starts the IDE with the built zip on [project] and runs [block] against it; the IDE is closed afterwards. */
object IdeScenario {
    fun run(name: String, project: Path, block: Driver.() -> Unit) = sessions(name, project) { it.start(block = block) }

    /** Installs the built zip once and hands out [IdeSessions] for a scenario that restarts the IDE on the same state. */
    fun sessions(name: String, project: Path, body: (IdeSessions) -> Unit) {
        val zip = Path.of(requireNotNull(System.getProperty("path.to.build.plugin")) { "path.to.build.plugin not set" })
        check(Files.isRegularFile(zip)) { "built plugin zip missing: $zip" }
        val ideVersion = requireNotNull(System.getProperty("ide.test.version")) { "ide.test.version not set" }
        val context = Starter.newContext(
            name,
            TestCase(IdeProductProvider.IU.copy(version = ideVersion, buildNumber = "", buildType = "release"), LocalProjectInfo(project)),
        )
        PluginConfigurator(context).installPluginFromPath(zip)
        context.addProjectToTrustedLocations(project)
        // The second start of a context shows a modal AI promotion that blocks the driver; it is the IDE's, not the plugin's.
        context.applyVMOptionsPatch { addSystemProperty("llm.show.ai.promotion.window.on.start", false) }
        body(IdeSessions(context))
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
