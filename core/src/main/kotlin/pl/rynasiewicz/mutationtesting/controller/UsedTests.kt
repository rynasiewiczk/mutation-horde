package pl.rynasiewicz.mutationtesting.controller

import java.nio.file.Path

/** A test a run used: its content hash when the run started and every source that related it. */
data class UsedTest(val hash: String = "", val provenance: List<String> = emptyList())

/** The test set a run depended on, so a later change to any of those files can mark the run stale. */
object UsedTests {
    /** Provenance of a test used because the run was unrestricted and so ran the full test set. */
    const val ALL = "all"

    /**
     * The [chosen] tests for a restricted run; the full test set, each marked [ALL], otherwise. Null when
     * that set is empty: a run always uses some test, so an empty set means it was not known, and must
     * not read as "depends on no test".
     */
    fun select(restricted: Boolean, chosen: Map<String, List<String>>, allTests: List<String>): Map<String, List<String>>? =
        (if (restricted) chosen else allTests.associateWith { listOf(ALL) }).ifEmpty { null }

    /**
     * The tests a run uses, as the entry points record them and seed reuse closures with. A [restricted] run uses its
     * [chosen] tests only when the adapter [selectsTests] (declares `testSelection`); an adapter that does not runs its
     * whole suite, so the run uses every test in [allTests]. Null when that set is empty, as in [select].
     */
    fun ofRun(restricted: Boolean, selectsTests: Boolean, chosen: Map<String, List<String>>, allTests: List<String>): Map<String, List<String>>? {
        val selected = restricted && selectsTests
        return select(selected, chosen, if (selected) emptyList() else allTests)
    }

    /** Hashes each used test, null for an unknown set; a file that is gone is left out, never recorded as an empty file. */
    fun hash(root: Path, used: Map<String, List<String>>?): Map<String, UsedTest>? {
        if (used == null) return null
        val hashes = Watch.hashFiles(root, used.keys)
        return used.mapNotNull { (path, provenance) -> hashes[path]?.let { path to UsedTest(it, provenance) } }.toMap()
    }
}
