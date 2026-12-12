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
    private val mapper = com.fasterxml.jackson.databind.ObjectMapper()
    private val fixtures: Path = Path.of(requireNotNull(System.getProperty("integration.fixtures.dir")) { "integration.fixtures.dir not set" })

    @Test
    fun `the wizard proposes StrykerJS once, writes the config and every setup step is OK`() {
        val project = FixtureCopy.of("js-ts", fixtures)
        assertFalse(Files.exists(project.resolve("node_modules")), "the wizard's setup step installs the dependencies")
        runWizard(project)
        assertTrue(Files.isDirectory(project.resolve("node_modules/@stryker-mutator/core")), "dependencies were installed by the setup step")
        val config = mapper.readTree(project.resolve(".mutation-controller.json").toFile())
        val workspaces = config["workspaces"]
        assertEquals(1, workspaces.size(), "exactly one workspace, no overlapping roots (F8)")
        assertTrue(workspaces[0]["adapter"]["describe"].any { it.asText().contains("adapters/strykerjs/") }, "the StrykerJS adapter is configured")
        assertEquals(".", workspaces[0]["root"].asText())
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
            for (step in listOf("Dependencies installed", "Adapter responds", "7 source files can be mutated")) {
                assertTrue(texts.any { it.contains(step) }, "step '$step' is OK: $texts")
            }
            // F10 by naming only: src/strings.test.ts pairs beside its source; test/math.test.js does not (known limitation, spec).
            assertTrue("1 of 2 have a matching test" in texts, "related tests step: $texts")
        }
    }
}
