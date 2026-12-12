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
            val rows = openWizardAndReadRows()
            assertEquals(1, rows.size, "one workspace row for the JS and TS fixture (no overlapping rows): $rows")
            assertTrue(rows.single().values.any { it.contains("StrykerJS") }, "StrykerJS is proposed: $rows")
            finishWizard()
            val result = ui.dialog("//div[@title='Mutation Testing Setup']")
            IdeScenario.eventually("the setup result", 600.seconds) { result.present() }
            val texts = result.getAllTexts().map { it.text }
            assertTrue(texts.any { it.startsWith("Mutation testing is ready") }, "setup is OK: $texts")
            // StrykerJS declares no build step, so the checklist has no "Adapter built" line.
            for (step in listOf("Dependencies installed", "Adapter responds", "source files can be mutated", "have a matching test")) {
                assertTrue(texts.any { it.contains(step) }, "step '$step' is OK: $texts")
            }
            click(result.button("Close"))
        }
    }

    private fun Driver.openWizardAndReadRows(): List<Map<Int, String>> {
        invokeAction("pl.rynasiewicz.mutationtesting.SetUpMutationTesting", now = false)
        val wizard = ui.dialog("//div[@title='Set Up Mutation Testing']")
        IdeScenario.eventually("the wizard dialog", 120.seconds) { wizard.present() }
        val table = wizard.table()
        IdeScenario.eventually("the workspace rows") { table.rowCount() > 0 }
        return table.content().values.toList()
    }

    private fun Driver.finishWizard() {
        val wizard: DialogUiComponent = ui.dialog("//div[@title='Set Up Mutation Testing']")
        fun texts() = wizard.getAllTexts().map { it.text }
        repeat(6) {
            if (wizard.button("Finish").isEnabled()) {
                click(wizard.button("Finish"))
                return
            }
            val before = texts()
            IdeScenario.eventually("Next enabled", describe = { "texts: ${texts()}" }) { wizard.button("Next").isEnabled() }
            click(wizard.button("Next"))
            IdeScenario.eventually("the next wizard step", 120.seconds, describe = { "still: ${texts()} checked=${runCatching { wizard.table().getValueAt(0, 0) }} next=${wizard.button("Next").isEnabled()}" }) { texts() != before }
        }
        throw AssertionError("Finish never became enabled; texts: ${texts()}")
    }
}
