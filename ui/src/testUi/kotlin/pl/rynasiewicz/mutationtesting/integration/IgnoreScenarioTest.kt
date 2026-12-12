package pl.rynasiewicz.mutationtesting.integration

import com.intellij.driver.sdk.invokeAction
import com.intellij.driver.sdk.ui.components.elements.button
import com.intellij.driver.sdk.ui.components.elements.dialog
import com.intellij.driver.sdk.ui.components.elements.textField
import com.intellij.driver.sdk.ui.ui
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/** Ignore... on a survivor writes the stryker-js marker; the next run counts that mutant Ignored and leaves it out of the score. */
class IgnoreScenarioTest {
    private val fixtures: Path = Path.of(requireNotNull(System.getProperty("integration.fixtures.dir")) { "integration.fixtures.dir not set" })
    private val reason = "equivalent mutant x plus 0 equals x"

    @Test
    fun `Ignore writes the marker above the survivor and the next run counts it Ignored`() {
        val project = FixtureCopy.of("js-ts", fixtures)
        val store = RunStore(project)
        IdeScenario.run("ignore", project) {
            completeWizard()
            val explorer = Explorer(this)
            explorer.open()
            explorer.runSrc(store, 1)

            val survivors = Survivors(this)
            // The survivor actions apply to a file target, not to a folder.
            val menu = survivors.perform("Ignore…") {
                explorer.select("strings.ts")
                IdeScenario.eventually("the survivors of strings.ts only", describe = { "items: ${survivors.items()}" }) { survivors.items().let { i -> i.isNotEmpty() && i.none { it.contains("math.js") } } }
                survivors.select("line 6")
            }
            assertEquals(true, menu["Ignore…"], "Ignore… is offered on a survivor: $menu")
            val dialog = ui.dialog("//div[@title='Ignore Mutant']")
            var refusal = ""
            IdeScenario.eventually("the Ignore Mutant dialog", 30.seconds, describe = { "refusal: $refusal" }) {
                refusal = ui.xx("//div[@class='IdeFrameImpl']").list().flatMap { f -> f.getAllTexts().map { it.text } }.filter { it.contains("not ignored") || it.contains("no longer") }.joinToString(" | ").ifEmpty { refusal }
                dialog.present()
            }
            dialog.textField().text = reason
            IdeScenario.eventually("Ignore enabled", describe = { "texts: ${dialog.getAllTexts().map { it.text }}" }) { dialog.button("Ignore").isEnabled() }
            click(dialog.button("Ignore"))
            invokeAction("SaveAll", now = false)

            val source = project.resolve("src/strings.ts")
            IdeScenario.eventually("the marker on disk", describe = { Files.readString(source) }) { Files.readAllLines(source).any { it.contains("Stryker disable") && it.contains(reason) } }
            val lines = Files.readAllLines(source)
            val marker = lines.indexOfFirst { it.contains("Stryker disable") }
            assertTrue(lines[marker + 1].contains("Number(s) + 0"), "the marker sits directly above the survivor's line: ${lines.subList(marker, marker + 2)}")
            assertTrue(lines[marker].contains("ArithmeticOperator"), "the marker names the mutator: ${lines[marker]}")
            assertTrue(lines[marker].contains("next-line"), "the marker covers the next line only, not the file: ${lines[marker]}")

            explorer.runSrc(store, 2)
        }
        val runs = store.reports().sortedBy { it.fileName.toString() }
        val before = StoredReport(runs[0])
        val after = StoredReport(runs[1])
        assertEquals("Ignored", after.mutant("src/strings.ts", "ArithmeticOperator", 7, "Number(s) - 0")["status"].asText(), "the marked mutant is Ignored (line shifted by the marker)")
        assertEquals(before.count("Survived") - 1, after.count("Survived"))
        assertEquals(before.count("Ignored") + 1, after.count("Ignored"))
        for (status in listOf("Killed", "Timeout", "NoCoverage", "CompileError", "RuntimeError")) assertEquals(before.count(status), after.count(status), "status $status is unchanged")
        val entry = com.fasterxml.jackson.databind.ObjectMapper().readTree(store.entries().maxOf { it }.toFile())
        assertEquals(after.score(), entry["mutationScore"].asDouble(), 0.01, "the history score is the recomputed one")
        FixtureCopy.delete(project)
    }
}
