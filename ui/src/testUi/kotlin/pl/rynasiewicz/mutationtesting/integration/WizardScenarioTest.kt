package pl.rynasiewicz.mutationtesting.integration

import com.intellij.driver.client.Driver
import com.intellij.driver.sdk.invokeAction
import com.intellij.driver.sdk.ui.components.elements.DialogUiComponent
import com.intellij.driver.sdk.ui.components.elements.button
import com.intellij.driver.sdk.ui.components.elements.dialog
import com.intellij.driver.sdk.ui.components.elements.table
import com.intellij.driver.sdk.ui.ui
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds
import java.nio.file.Files
import java.nio.file.Path

/** Set Up Mutation Testing on the JS + TS fixture, in a real IDE (ADR 0034): state on disk and the result dialog. */
class WizardScenarioTest {
    private val fixtures: Path = Path.of(requireNotNull(System.getProperty("integration.fixtures.dir")) { "integration.fixtures.dir not set" })

    @Test
    fun `the wizard proposes StrykerJS once, writes the config and every setup step is OK`() {
        val project = FixtureCopy.of("js-ts", fixtures).also { FixtureCopy.npmCi(it) }
        runWizard(project)
        assertTrue(Files.isRegularFile(project.resolve(".mutation-controller.json")), ".mutation-controller.json is written")
        assertFalse(Files.readString(project.resolve(".mutation-controller.json")).isBlank())
        FixtureCopy.delete(project)
    }

    @Test
    fun `with pnpm-lock yaml present the setup step installs with pnpm`() {
        val project = FixtureCopy.of("js-ts", fixtures)
        FixtureCopy.usePnpm(project)
        assertFalse(Files.exists(project.resolve("node_modules")))
        runWizard(project)
        assertTrue(Files.isDirectory(project.resolve("node_modules/.pnpm")), "node_modules has pnpm's layout")
        assertFalse(Files.exists(project.resolve("package-lock.json")), "npm was not used")
        FixtureCopy.delete(project)
    }

    /** Opens the wizard, ticks nothing it has not proposed, finishes it and asserts the result dialog reports a ready setup. */
    private fun runWizard(project: Path) {
        IdeScenario.run("wizard", project) {
            val texts = completeWizard()
            assertTrue(texts.any { it.startsWith("Mutation testing is ready") }, "setup is OK: $texts")
            // StrykerJS declares no build step, so the checklist has no "Adapter built" line.
            for (step in listOf("Dependencies installed", "Adapter responds", "source files can be mutated", "have a matching test")) {
                assertTrue(texts.any { it.contains(step) }, "step '$step' is OK: $texts")
            }
        }
    }
}
