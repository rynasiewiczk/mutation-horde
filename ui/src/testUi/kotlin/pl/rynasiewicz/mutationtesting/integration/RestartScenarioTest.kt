package pl.rynasiewicz.mutationtesting.integration

import com.intellij.driver.sdk.invokeAction
import com.intellij.driver.sdk.ui.components.elements.dialog
import com.intellij.driver.sdk.ui.ui
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** A second IDE start on the same project and state shows the last results and keeps what the first one knew. */
class RestartScenarioTest {
    private val fixtures: Path = Path.of(requireNotNull(System.getProperty("integration.fixtures.dir")) { "integration.fixtures.dir not set" })
    private val spaced = "src/with space/spaced.js"

    @Test
    fun `the results, the Outdated state and the reuse source survive an IDE restart`() {
        val project = FixtureCopy.of("js-ts", fixtures)
        val store = RunStore(project)
        var rowsBeforeRestart = emptyList<String>()
        IdeScenario.sessions("restart", project) { ide ->
            ide.start {
                completeWizard()
                val explorer = Explorer(this)
                explorer.open()
                explorer.runTarget("strings.ts", project, store, 1)
                // Edited before run 2, so run 2 is the baseline that already holds the edit: a file changed after the
                // prior run and outside the target's import closure is a re-test (ADR 0030), which would hide reuse.
                val edited = project.resolve("src/strings.ts")
                Files.writeString(edited, Files.readString(edited) + "// edited by the scenario\n")
                invokeAction("Synchronize", now = false)
                explorer.runTarget("with space", project, store, 2)
                explorer.refreshAndExpand()
                IdeScenario.eventually("strings.ts shown Outdated", describe = { "rows: ${explorer.allRows()}" }) { explorer.allRows().any { it.contains("strings.ts") && it.contains("Outdated") } }
                rowsBeforeRestart = explorer.allRows()
            }
            val stored = store.snapshot()
            assertTrue(Files.isRegularFile(project.resolve(".mutation-controller.json")), "the configuration is on disk")

            ide.start(IndicatorWait.Lenient) {
                val explorer = Explorer(this)
                explorer.open()
                IdeScenario.eventually("the Explorer lists the targets again", describe = { "rows: ${explorer.allRows()}" }) { explorer.allRows().any { it.contains("spaced.js") && it.contains("%") } }
                assertEquals(rowsBeforeRestart, explorer.allRows(), "the last results and the Outdated state are shown as before the restart")
                Thread.sleep(5_000)
                assertFalse(ui.dialog("//div[@title='Set Up Mutation Testing']").present(), "no setup wizard is offered for a configured project")
                assertEquals(stored, store.snapshot(), "starting the IDE writes no report or history entry")

                // The run before the restart is still the reuse source.
                val started = explorer.runTarget("with space", project, store, 3)
                val reused = store.entryOf(store.reportsInOrder()[2])["reused"]
                assertFalse(started, "an unchanged run after the restart starts no adapter")
                assertEquals(setOf(spaced), reused.properties().map { it.key }.toSet(), "the unchanged file is reused")
                assertEquals(store.entryOf(store.reportsInOrder()[1])["runId"].asText(), reused[spaced]["from"].asText(), "from the run made before the restart")
                assertTrue(explorer.allRows().any { it.contains("strings.ts") && it.contains("Outdated") }, "strings.ts is still Outdated: ${explorer.allRows()}")
            }
        }
        FixtureCopy.delete(project)
    }
}
