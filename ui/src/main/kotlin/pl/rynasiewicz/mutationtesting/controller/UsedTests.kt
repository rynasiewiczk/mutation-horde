package pl.rynasiewicz.mutationtesting.controller

import java.nio.file.Path

/** A test a run used: its content hash when the run started and every source that related it. */
data class UsedTest(val hash: String = "", val provenance: List<String> = emptyList())

/** The test set a run depended on, so a later change to any of those files can mark the run stale. */
object UsedTests {
    /** Provenance of a test used because the run was unrestricted and so ran the full test set. */
    const val ALL = "all"

    /** The [chosen] tests for a restricted run; the full test set, each marked [ALL], otherwise. */
    fun select(restricted: Boolean, chosen: Map<String, List<String>>, allTests: List<String>): Map<String, List<String>> =
        if (restricted) chosen else allTests.associateWith { listOf(ALL) }

    /** Hashes each used test; a file that is gone is left out, never recorded as an empty file. */
    fun hash(root: Path, used: Map<String, List<String>>): Map<String, UsedTest> {
        val hashes = Watch.hashFiles(root, used.keys)
        return used.mapNotNull { (path, provenance) -> hashes[path]?.let { path to UsedTest(it, provenance) } }.toMap()
    }
}
