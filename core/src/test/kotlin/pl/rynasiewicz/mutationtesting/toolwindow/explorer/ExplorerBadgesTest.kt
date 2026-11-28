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
        assertEquals("Rerun to refresh the score\nOutdated: source changed since the last full run:\nlib/a.dart\nlib/b.dart", tip)
    }

    @Test
    fun `a FRESH tooltip says inputs unchanged, not re-verified, and keeps the score counts`() {
        val tip = ExplorerBadges.tooltip(Staleness.FRESH, "3 killed / 1 survived / 0 excluded")
        assertEquals("Nothing to do\nInputs unchanged since the last full run (not re-verified)\n3 killed / 1 survived / 0 excluded", tip)
    }

    private fun parentScored(path: String, reason: StaleReason) =
        ExplorerTarget(path, Staleness(reason), ScoreLabel("50.00%", null, source = "lib"), emptyList(), ExplorerModel.FALLBACK_NOTE)

    private fun dismissed(path: String) =
        ExplorerTarget(path, Staleness.FRESH, ScoreLabel("-", null), listOf(test), null, dismissed = true)

    @Test
    fun `a mixed folder rolls up per kind, zero counts omitted`() {
        val tree = folder(
            "lib",
            file("lib/a.dart", StaleReason.NO_RUN), file("lib/b.dart", StaleReason.NO_RUN), file("lib/c.dart", StaleReason.NO_RUN),
            file("lib/d.dart", StaleReason.SOURCE_CHANGED), file("lib/e.dart", StaleReason.TESTS_CHANGED),
            untested("lib/f.dart"),
            file("lib/g.dart", StaleReason.FRESH),
        )
        assertEquals("3 not run · 2 outdated · 1 no related tests", ExplorerBadges.rollUp(tree))
        assertEquals("2 outdated", ExplorerBadges.rollUp(folder("lib", file("lib/a.dart", StaleReason.PARTIAL_ONLY), file("lib/b.dart", StaleReason.DEPS_MAYBE))))
        assertEquals("1 not run", ExplorerBadges.rollUp(folder("lib", file("lib/a.dart", StaleReason.NO_RUN), file("lib/b.dart", StaleReason.FRESH))))
    }

    @Test
    fun `an all-fresh folder has no roll-up`() {
        assertNull(ExplorerBadges.rollUp(folder("lib", file("lib/b.dart", StaleReason.FRESH), dismissed("lib/c.dart"))))
    }

    @Test
    fun `nested folders sum their counts`() {
        val tree = folder(
            "lib",
            file("lib/a.dart", StaleReason.NO_RUN),
            folder("lib/x", file("lib/x/c.dart", StaleReason.NO_RUN), file("lib/x/d.dart", StaleReason.SOURCE_CHANGED), folder("lib/x/y", untested("lib/x/y/e.dart"))),
        )
        assertEquals("2 not run · 1 outdated · 1 no related tests", ExplorerBadges.rollUp(tree))
    }

    @Test
    fun `a parent-scored file is not no related tests, and is outdated only with its parent run`() {
        assertNull(ExplorerBadges.rollUp(folder("lib", parentScored("lib/a.dart", StaleReason.FRESH))))
        assertEquals("1 outdated", ExplorerBadges.rollUp(folder("lib", parentScored("lib/a.dart", StaleReason.SOURCE_CHANGED))))
    }

    @Test
    fun `a dismissed file counts as up to date`() {
        assertEquals("1 not run", ExplorerBadges.rollUp(folder("lib", dismissed("lib/a.dart"), file("lib/b.dart", StaleReason.NO_RUN))))
    }

    @Test
    fun `needs attention hides FRESH files and folders left empty`() {
        val roots = listOf(
            ExplorerRoot(
                "app",
                listOf(file("lib/a.dart", StaleReason.TESTS_CHANGED), file("lib/b.dart", StaleReason.FRESH), file("lib/y/e.dart", StaleReason.FRESH)),
                nodes = listOf(folder("lib", file("lib/a.dart", StaleReason.TESTS_CHANGED), file("lib/b.dart", StaleReason.FRESH), folder("lib/y", file("lib/y/e.dart", StaleReason.FRESH)))),
            ),
            ExplorerRoot("fresh", listOf(file("lib/f.dart", StaleReason.FRESH))),
        )
        val shown = ExplorerBadges.needsAttention(roots)
        assertEquals(listOf("app"), shown.map { it.workspace })
        assertEquals(listOf("lib/a.dart"), shown.single().targets.map { it.path })
        val lib = shown.single().nodes.single() as ExplorerFolder
        assertEquals(listOf("lib/a.dart"), lib.children.map { it.path })
    }

    @Test
    fun `needs attention keeps not-run, outdated and no-related-tests files and drops fresh and dismissed ones`() {
        val kept = listOf(file("lib/a.dart", StaleReason.NO_RUN), file("lib/b.dart", StaleReason.TESTS_CHANGED), untested("lib/c.dart"))
        val dropped = listOf(file("lib/d.dart", StaleReason.FRESH), dismissed("lib/e.dart"), parentScored("lib/f.dart", StaleReason.FRESH))
        val tree = folder("lib", *(kept + dropped).toTypedArray())
        val shown = ExplorerBadges.needsAttention(listOf(ExplorerRoot("app", kept + dropped, nodes = listOf(tree)))).single()
        assertEquals(listOf("lib/a.dart", "lib/b.dart", "lib/c.dart"), shown.targets.map { it.path })
        assertEquals(listOf("lib/a.dart", "lib/b.dart", "lib/c.dart"), (shown.nodes.single() as ExplorerFolder).children.map { it.path })
    }

    @Test
    fun `needs attention keeps a parent-scored file only while its parent run is outdated`() {
        val outdated = parentScored("lib/a.dart", StaleReason.SOURCE_CHANGED)
        val tree = folder("lib", outdated)
        assertEquals(listOf("lib/a.dart"), ExplorerBadges.needsAttention(listOf(ExplorerRoot("app", listOf(outdated), nodes = listOf(tree)))).single().targets.map { it.path })
    }

    @Test
    fun `needs attention keeps a folder when any descendant is kept`() {
        val deep = file("lib/x/y/z.dart", StaleReason.NO_RUN)
        val tree = folder("lib", file("lib/a.dart", StaleReason.FRESH), folder("lib/x", folder("lib/x/y", deep), file("lib/x/b.dart", StaleReason.FRESH)))
        val shown = ExplorerBadges.needsAttention(listOf(ExplorerRoot("app", listOf(deep), nodes = listOf(tree)))).single()
        val x = (shown.nodes.single() as ExplorerFolder).children.single() as ExplorerFolder
        assertEquals(listOf("lib/x/y"), x.children.map { it.path })
    }

    @Test
    fun `run targets are the runnable not-run and outdated files whatever the filter shows`() {
        val files = listOf(
            file("lib/a.dart", StaleReason.NO_RUN), file("lib/b.dart", StaleReason.SOURCE_CHANGED), file("lib/c.dart", StaleReason.FRESH),
            untested("lib/d.dart"), dismissed("lib/e.dart"),
        )
        val tree = folder("lib", *files.toTypedArray())
        val unfiltered = listOf(tree)
        val filtered = ExplorerBadges.needsAttention(listOf(ExplorerRoot("app", files, nodes = unfiltered))).single().nodes
        assertEquals("lib/a.dart,lib/b.dart", ExplorerBadges.staleTargets(unfiltered))
        assertEquals(ExplorerBadges.staleTargets(unfiltered), ExplorerBadges.staleTargets(filtered))
        assertNull(ExplorerBadges.staleTargets(listOf(untested("lib/d.dart"), dismissed("lib/e.dart"))))
    }

    @Test
    fun `a file with no related tests badges no related tests whatever its reason`() {
        assertEquals("No related tests found", ExplorerBadges.badge(untested("lib/a.dart")))
        assertEquals("No related tests found", ExplorerBadges.badge(untested("lib/a.dart", StaleReason.SOURCE_CHANGED)))
        assertEquals("Not run yet", ExplorerBadges.badge(file("lib/b.dart", StaleReason.NO_RUN)))
        assertNull(ExplorerBadges.badge(file("lib/b.dart", StaleReason.FRESH)))
    }

    @Test
    fun `a file with no related tests says it cannot run`() {
        assertEquals("Write a test, or add a related-test pattern\nNo related tests, cannot run\n3 killed", ExplorerBadges.tooltip(untested("lib/a.dart"), "3 killed"))
        assertEquals("Run mutation testing on it\nNo full run yet", ExplorerBadges.tooltip(file("lib/b.dart", StaleReason.NO_RUN), null))
    }

    @Test
    fun `a file with no related tests but a folder-run score says where the score came from`() {
        val scored = untested("lib/nav/a.dart").copy(score = ScoreLabel("0.00%", null, "0 killed", source = "lib/nav"))
        assertEquals("No own tests · scored via lib/nav/", ExplorerBadges.badge(scored))
        assertEquals(
            "Run the parent folder to refresh the score\nNo related tests, cannot run on its own\nScore is this file's slice of the lib/nav/ run\n0 killed",
            ExplorerBadges.tooltip(scored, "0 killed"),
        )
    }

    @Test
    fun `needs attention keeps files with no related tests`() {
        val tree = folder("lib", untested("lib/a.dart"), file("lib/b.dart", StaleReason.FRESH))
        assertEquals("1 no related tests", ExplorerBadges.rollUp(tree))
        assertEquals(listOf("app"), ExplorerBadges.needsAttention(listOf(ExplorerRoot("app", listOf(untested("lib/a.dart")), nodes = listOf(tree)))).map { it.workspace })
    }

    @Test
    fun `each reason's tooltip starts with its action sentence`() {
        StaleReason.entries.forEach { reason ->
            val action = ExplorerStatus.presentation(ExplorerStatus.state(reason)).tooltipAction
            assertTrue(ExplorerBadges.tooltip(Staleness(reason, listOf("lib/a.dart")), null).startsWith(action + "\n"), reason.name)
        }
    }

    @Test
    fun `tests added and tests changed badge differently`() {
        val added = file("lib/a.dart", StaleReason.TESTS_CHANGED, "test/new_test.dart").copy(testChange = TestChange.ADDED)
        assertEquals("Outdated: tests added", ExplorerBadges.badge(added))
        assertEquals("Outdated: tests changed", ExplorerBadges.badge(file("lib/a.dart", StaleReason.TESTS_CHANGED, "test/a_test.dart")))
        assertTrue(ExplorerBadges.tooltip(added, null).contains("test/new_test.dart"))
    }

    @Test
    fun `no flaky warning shows nothing`() {
        assertNull(ExplorerBadges.flaky(emptyList()))
        assertNull(ExplorerBadges.flaky(listOf("run exited with code 1", "mutator selection not supported")))
    }

    @Test
    fun `event names alone give the note, with every warning left in rest`() {
        val note = ExplorerBadges.flaky(listOf("other"), listOf("b", "a"))!!
        assertEquals(listOf("a", "b"), note.names)
        assertEquals(listOf("other"), note.rest)
        assertEquals("2 flaky tests", note.label)
    }

    @Test
    fun `padded event names merge with the bare name and a blank one is ignored`() {
        assertEquals(listOf("a"), ExplorerBadges.flaky(listOf("flaky test: a"), listOf(" a", " "))!!.names)
        assertNull(ExplorerBadges.flaky(emptyList(), listOf(" ")))
    }

    @Test
    fun `an empty names list and no warning shows no badge`() {
        assertNull(ExplorerBadges.flaky(emptyList(), emptyList()))
        assertNull(ExplorerBadges.flaky(listOf("other"), emptyList()))
    }

    @Test
    fun `event names and the legacy warning for the same test count once, and the warning leaves rest`() {
        val note = ExplorerBadges.flaky(listOf("flaky test: a", "flaky test: c", "other"), listOf("a", "b", "b"))!!
        assertEquals(listOf("a", "b", "c"), note.names)
        assertEquals(listOf("other"), note.rest)
    }

    @Test
    fun `one flaky test and many are worded apart`() {
        assertEquals("1 flaky test", ExplorerBadges.flaky(listOf("flaky test: a"))!!.label)
        assertEquals("2 flaky tests", ExplorerBadges.flaky(listOf("flaky test: a", "flaky test: b"))!!.label)
    }

    @Test
    fun `flaky names are listed once each, shard prefix dropped`() {
        val note = ExplorerBadges.flaky(listOf("shard 0 warning: flaky test: b_test", "flaky test: a_test", "flaky test: b_test", "other"))!!
        assertEquals("2 flaky tests", note.label)
        assertEquals(listOf("a_test", "b_test"), note.names)
        assertEquals(listOf("other"), note.rest)
        assertEquals("2 flaky tests: kills may be unreliable", note.line)
        assertEquals(listOf("a_test", "b_test"), note.listed)
    }

    @Test
    fun `the singular line says flaky test`() {
        assertEquals("1 flaky test: kills may be unreliable", ExplorerBadges.flaky(listOf("flaky test: a"))!!.line)
    }

    @Test
    fun `more than ten flaky names are cut to ten and a count of the rest`() {
        val names = (1..13).map { "t%02d".format(it) }
        val note = ExplorerBadges.flaky(names.map { "flaky test: $it" })!!
        assertEquals(names.take(10) + "...and 3 more", note.listed)
        assertEquals(names.take(10), ExplorerBadges.flaky(names.take(10).map { "flaky test: $it" })!!.listed)
    }
}
