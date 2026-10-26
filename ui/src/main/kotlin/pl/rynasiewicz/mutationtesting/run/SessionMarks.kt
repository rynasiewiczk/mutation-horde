package pl.rynasiewicz.mutationtesting.run

import pl.rynasiewicz.mutationtesting.model.LastRun
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

/** A tree entry's dot for this session's mutation runs, worst first. */
enum class RunMark { FAILED, MODIFIED, PASSED }

/** A mutation run finished this session: its folder, the tests it used, and the files it covered as it left them. */
data class SessionRun(
    val folder: String,
    val nested: Boolean,
    val tests: List<String>,
    val passed: Boolean,
    val snapshot: Map<String, String>,
)

/**
 * Passed when the run exited cleanly and the history now holds a run of it (history dates are to the
 * minute) that did not fail and left no survivors.
 */
fun runPassed(lastRun: LastRun?, started: Instant, exitCode: Int): Boolean =
    exitCode == 0 && lastRun != null && !lastRun.date.isBefore(started.truncatedTo(ChronoUnit.MINUTES)) &&
        !lastRun.failed && lastRun.survived == 0

/** Modified wins over the run's result once any covered file differs from [SessionRun.snapshot]. */
fun runMark(run: SessionRun, current: Map<String, String>): RunMark = when {
    current != run.snapshot -> RunMark.MODIFIED
    run.passed -> RunMark.PASSED
    else -> RunMark.FAILED
}

/** The worst of [marks], or none when there are none. */
fun aggregateMark(marks: List<RunMark?>): RunMark? = marks.filterNotNull().minOrNull()

/**
 * Content hashes, keyed by path relative to [appRoot], of the folder's Dart files (nested or own only)
 * and the tests; [folder] may also be a single Dart file. Missing files are left out, so a deleted or
 * added file also changes the map.
 */
fun snapshotFiles(appRoot: Path, folder: String, nested: Boolean, tests: List<String>): Map<String, String> {
    val dir = appRoot.resolve(folder)
    val libFiles = when {
        dir.isRegularFile() -> listOf(dir)
        !Files.isDirectory(dir) -> emptyList()
        else -> (if (nested) Files.walk(dir) else Files.list(dir)).use { s ->
            s.filter { it.isRegularFile() && it.name.endsWith(".dart") }.toList()
        }
    }
    val files = libFiles + tests.map(appRoot::resolve).filter { it.isRegularFile() }
    return files.associate { appRoot.relativize(it).toString().replace('\\', '/') to hash(it) }
}

private fun hash(file: Path): String =
    MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)).joinToString("") { "%02x".format(it) }
