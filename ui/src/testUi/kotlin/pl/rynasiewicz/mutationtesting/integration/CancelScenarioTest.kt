package pl.rynasiewicz.mutationtesting.integration

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/** Cancelling a run from the Run window after its first mutant result leaves the stored state untouched and no process behind. */
class CancelScenarioTest {
    private val fixtures: Path = Path.of(requireNotNull(System.getProperty("integration.fixtures.dir")) { "integration.fixtures.dir not set" })

    @Test
    fun `cancel after the first mutant result changes nothing stored and leaves no process`() {
        val project = FixtureCopy.of("js-ts", fixtures)
        val store = RunStore(project)
        val adapter = AdapterProcess(project)
        IdeScenario.run("cancel", project) {
            completeWizard()
            val explorer = Explorer(this)
            explorer.open()
            explorer.select("src")
            IdeScenario.eventually("Run enabled", describe = { explorer.state("Run") }) { explorer.isEnabled("Run") }
            explorer.press("Run")
            IdeScenario.eventually("the baseline run stored", 240.seconds, describe = { "files: ${store.files()}" }) { store.reports().size == 1 && store.entries().size == 1 }
            IdeScenario.eventually("Run enabled again", describe = { explorer.state("Run") }) { explorer.isEnabled("Run") && adapter.eventsFile() == null }
            explorer.press("Refresh")
            IdeScenario.eventually("the baseline score on math.js", describe = { "rows: ${explorer.allRows()}" }) { explorer.allRows().any { it.contains("math.js") && it.contains("%") } }
            FixtureCopy.commitAll(project)
            val before = store.snapshot()

            explorer.press("Run")
            IdeScenario.eventually("a mutant result event of the second run", 120.seconds, describe = { adapter.debug() + " " + explorer.state("Run") }) { adapter.hasMutantResult() }
            val tree = adapter.tree()
            assertTrue(tree.isNotEmpty(), "the adapter process tree was seen")
            RunConsole.stop(this)
            IdeScenario.eventually("the adapter has ended", 60.seconds, describe = { "alive: ${tree.filter { ProcessHandle.of(it).map { h -> h.isAlive }.orElse(false) }}" }) { adapter.eventsFile() == null }
            Thread.sleep(10_000)
            val alive = tree.filter { ProcessHandle.of(it).map { h -> h.isAlive }.orElse(false) }
            assertTrue(alive.isEmpty(), "no process of the cancelled run is alive after 10 s: $alive")

            assertEquals(before, store.snapshot(), "stored reports and history are byte-identical")
            assertEquals("", FixtureCopy.gitStatus(project), "the fixture is clean (no in-place mutation left)")
            // .stryker-tmp is git-ignored, so the status above cannot see a sandbox the cancelled run left behind.
            val sandboxes = project.resolve(".stryker-tmp").let { dir -> if (Files.isDirectory(dir)) Files.list(dir).use { s -> s.map { it.fileName.toString() }.toList() } else emptyList() }
            assertTrue(sandboxes.none { it.startsWith("sandbox") }, "no sandbox of the cancelled run is left: $sandboxes")
            IdeScenario.eventually("Run enabled after the cancel", describe = { explorer.state("Run") }) { explorer.isEnabled("Run") }
            IdeScenario.eventually("the src row explains the cancelled run", describe = { "rows: ${explorer.allRows()}" }) { explorer.allRows().any { it.contains("src") && it.contains("no score") && it.contains("cancelled") } }

            explorer.press("Run")
            IdeScenario.eventually("the next run stores a second report", 240.seconds, describe = { "files: ${store.files()}" }) { store.reports().size == 2 && store.entries().size == 2 }
            IdeScenario.eventually("the cancelled-run note is gone", describe = { "rows: ${explorer.allRows()}" }) { explorer.allRows().let { rows -> rows.none { it.contains("cancelled") } && rows.any { it.contains("src") && it.contains("%") } } }
        }
        FixtureCopy.delete(project)
    }
}
