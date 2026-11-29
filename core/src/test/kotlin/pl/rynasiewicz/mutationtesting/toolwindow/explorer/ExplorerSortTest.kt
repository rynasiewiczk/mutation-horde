package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.StaleReason
import pl.rynasiewicz.mutationtesting.controller.Staleness
import pl.rynasiewicz.mutationtesting.discovery.RelatedTest

class ExplorerSortTest {
    private val test = RelatedTest("test/a_test.dart", listOf("import"))

    private fun file(path: String, reason: StaleReason) =
        ExplorerTarget(path, Staleness(reason), ScoreLabel("-", null), listOf(test), null)

    private fun untested(path: String) =
        ExplorerTarget(path, Staleness.NO_RUN, ScoreLabel("-", null), emptyList(), ExplorerModel.FALLBACK_NOTE)

    private fun folder(path: String, vararg children: ExplorerNode) =
        ExplorerFolder(path, Staleness.FRESH, ScoreLabel("-", null), emptyList(), null, children.toList())

    private fun names(nodes: List<ExplorerNode>) = nodes.map { it.path }

    @Test
    fun `siblings sort by severity then name, no related tests first`() {
        val nodes = listOf(
            file("lib/a.dart", StaleReason.FRESH), file("lib/b.dart", StaleReason.NO_RUN), file("lib/c.dart", StaleReason.SOURCE_CHANGED),
            untested("lib/d.dart"), file("lib/e.dart", StaleReason.NO_RUN),
        )
        assertEquals(listOf("lib/d.dart", "lib/c.dart", "lib/b.dart", "lib/e.dart", "lib/a.dart"), names(ExplorerSort.byStatus(nodes)))
    }

    @Test
    fun `a folder sorts by its worst descendant, and its children are sorted too`() {
        val calm = folder("lib/calm", file("lib/calm/a.dart", StaleReason.FRESH))
        val worst = folder("lib/worst", file("lib/worst/a.dart", StaleReason.FRESH), folder("lib/worst/x", file("lib/worst/x/z.dart", StaleReason.SOURCE_CHANGED), untested("lib/worst/x/b.dart")))
        val sorted = ExplorerSort.byStatus(listOf(calm, file("lib/m.dart", StaleReason.NO_RUN), worst))
        assertEquals(listOf("lib/worst", "lib/m.dart", "lib/calm"), names(sorted))
        val x = (sorted[0] as ExplorerFolder).children.first() as ExplorerFolder
        assertEquals(listOf("lib/worst/x/b.dart", "lib/worst/x/z.dart"), names(x.children))
    }

    @Test
    fun `a dismissed file sorts as fresh`() {
        val dismissed = file("lib/a.dart", StaleReason.FRESH).copy(dismissed = true)
        val sorted = ExplorerSort.byStatus(listOf(dismissed, file("lib/c.dart", StaleReason.FRESH), file("lib/b.dart", StaleReason.NO_RUN)))
        assertEquals(listOf("lib/b.dart", "lib/a.dart", "lib/c.dart"), names(sorted))
    }

    @Test
    fun `the preference is off by default and persists`() {
        val store = mutableMapOf<String, Boolean>()
        val pref = ExplorerSort.Preference({ k, d -> store[k] ?: d }, { k, v -> store[k] = v })
        assertFalse(pref.enabled)
        pref.enabled = true
        assertTrue(ExplorerSort.Preference({ k, d -> store[k] ?: d }, { k, v -> store[k] = v }).enabled)
    }
}
