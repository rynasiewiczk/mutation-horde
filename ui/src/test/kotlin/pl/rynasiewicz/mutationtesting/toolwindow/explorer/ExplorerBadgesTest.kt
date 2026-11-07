package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.StaleReason
import pl.rynasiewicz.mutationtesting.controller.Staleness
import pl.rynasiewicz.mutationtesting.discovery.RelatedTest

class ExplorerBadgesTest {
    private val test = RelatedTest("test/a_test.dart", listOf("import"))

    private fun file(path: String, reason: StaleReason, vararg changed: String) =
        ExplorerTarget(path, Staleness(reason, changed.toList()), ScoreLabel("-", null), listOf(test), null)

    private fun untested(path: String, reason: StaleReason = StaleReason.NO_RUN) =
        ExplorerTarget(path, Staleness(reason), ScoreLabel("-", null), emptyList(), ExplorerModel.FALLBACK_NOTE)

    private fun folder(path: String, vararg children: ExplorerNode) =
        ExplorerFolder(path, Staleness.FRESH, ScoreLabel("-", null), emptyList(), null, children.toList())

    @Test
    fun `every reason but FRESH has its own badge`() {
        val badges = StaleReason.entries.filter { it != StaleReason.FRESH }.map { ExplorerBadges.badge(it) }
        assertTrue(badges.all { !it.isNullOrBlank() })
        assertEquals(badges.size, badges.toSet().size)
        assertNull(ExplorerBadges.badge(StaleReason.FRESH))
    }

    @Test
    fun `the tooltip lists the changed paths under the reason`() {
        val tip = ExplorerBadges.tooltip(Staleness(StaleReason.SOURCE_CHANGED, listOf("lib/a.dart", "lib/b.dart")), null)
        assertEquals("Source changed since the last full run:\nlib/a.dart\nlib/b.dart", tip)
    }

    @Test
    fun `a FRESH tooltip says inputs unchanged, not re-verified, and keeps the score counts`() {
        val tip = ExplorerBadges.tooltip(Staleness.FRESH, "3 killed / 1 survived / 0 excluded")
        assertEquals("Inputs unchanged since the last full run (not re-verified)\n3 killed / 1 survived / 0 excluded", tip)
    }

    @Test
    fun `a folder rolls up its descendant files by reason, FRESH left out`() {
        val tree = folder(
            "lib",
            file("lib/a.dart", StaleReason.SOURCE_CHANGED),
            file("lib/b.dart", StaleReason.FRESH),
            folder("lib/x", file("lib/x/c.dart", StaleReason.SOURCE_CHANGED), file("lib/x/d.dart", StaleReason.NO_RUN)),
        )
        assertEquals(mapOf(StaleReason.NO_RUN to 1, StaleReason.SOURCE_CHANGED to 2), ExplorerBadges.counts(tree))
        assertEquals("3/4 need a run", ExplorerBadges.rollUp(tree))
        assertNull(ExplorerBadges.rollUp(folder("lib", file("lib/b.dart", StaleReason.FRESH))))
    }

    @Test
    fun `stale only hides FRESH files and folders left empty`() {
        val roots = listOf(
            ExplorerRoot(
                "app",
                listOf(file("lib/a.dart", StaleReason.TESTS_CHANGED), file("lib/b.dart", StaleReason.FRESH), file("lib/y/e.dart", StaleReason.FRESH)),
                nodes = listOf(folder("lib", file("lib/a.dart", StaleReason.TESTS_CHANGED), file("lib/b.dart", StaleReason.FRESH), folder("lib/y", file("lib/y/e.dart", StaleReason.FRESH)))),
            ),
            ExplorerRoot("fresh", listOf(file("lib/f.dart", StaleReason.FRESH))),
        )
        val shown = ExplorerBadges.staleOnly(roots)
        assertEquals(listOf("app"), shown.map { it.workspace })
        assertEquals(listOf("lib/a.dart"), shown.single().targets.map { it.path })
        val lib = shown.single().nodes.single() as ExplorerFolder
        assertEquals(listOf("lib/a.dart"), lib.children.map { it.path })
    }

    @Test
    fun `a file with no related tests badges no tests whatever its reason`() {
        assertEquals("no tests", ExplorerBadges.badge(untested("lib/a.dart")))
        assertEquals("no tests", ExplorerBadges.badge(untested("lib/a.dart", StaleReason.SOURCE_CHANGED)))
        assertEquals("no run", ExplorerBadges.badge(file("lib/b.dart", StaleReason.NO_RUN)))
        assertNull(ExplorerBadges.badge(file("lib/b.dart", StaleReason.FRESH)))
    }

    @Test
    fun `a file with no related tests says it cannot run`() {
        assertEquals("No related tests, cannot run\n3 killed", ExplorerBadges.tooltip(untested("lib/a.dart"), "3 killed"))
        assertEquals("No full run yet", ExplorerBadges.tooltip(file("lib/b.dart", StaleReason.NO_RUN), null))
    }

    @Test
    fun `a file with no related tests but a folder-run score says where the score came from`() {
        val scored = untested("lib/nav/a.dart").copy(score = ScoreLabel("0.00%", null, "0 killed", source = "lib/nav"))
        assertEquals("no tests of its own · scored by lib/nav/ run", ExplorerBadges.badge(scored))
        assertEquals(
            "No related tests, cannot run on its own\nScore is this file's slice of the lib/nav/ run\n0 killed",
            ExplorerBadges.tooltip(scored, "0 killed"),
        )
    }

    @Test
    fun `files with no related tests are not counted or kept as needing a run`() {
        val tree = folder("lib", untested("lib/a.dart"), file("lib/b.dart", StaleReason.FRESH))
        assertEquals(emptyMap<StaleReason, Int>(), ExplorerBadges.counts(tree))
        assertNull(ExplorerBadges.rollUp(tree))
        assertEquals(emptyList<ExplorerRoot>(), ExplorerBadges.staleOnly(listOf(ExplorerRoot("app", listOf(untested("lib/a.dart")), nodes = listOf(tree)))))
    }
}
