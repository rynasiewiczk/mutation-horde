package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

enum class Freshness { NO_RUN, FRESH, STALE }

/** The files a workspace's `watch` globs match, by `/`-separated workspace-relative path, with a content hash each. */
object Watch {
    fun fingerprint(root: Path, globs: List<String>): Map<String, String> {
        if (globs.isEmpty() || !Files.isDirectory(root)) return emptyMap()
        val matchers = globs.map { FileSystems.getDefault().getPathMatcher("glob:$it") }
        return Files.walk(root).use { paths ->
            paths.filter(Files::isRegularFile).toList()
        }.mapNotNull { file ->
            val relative = root.relativize(file)
            if (matchers.none { it.matches(relative) }) return@mapNotNull null
            relative.joinToString("/") to hash(Files.readAllBytes(file))
        }.toMap()
    }

    /**
     * The workspace-relative [paths] that are readable files under [root], with a content hash each.
     * A file that is gone or cannot be read is left out rather than failing the caller.
     */
    fun hashFiles(root: Path, paths: Set<String>): Map<String, String> = paths.mapNotNull { path ->
        runCatching { path to hash(Files.readAllBytes(root.resolve(path))) }.getOrNull()
    }.toMap()

    fun hash(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/**
 * Whether a target's last full run still describes the code: stale once a watched file's content
 * differs from what it was when that run started (an mtime change alone does not count). While the
 * target runs, the tool's own in-place edits never make it stale. With no `watch` globs on either
 * side, the run's report files are compared instead, via [currentSources], so the dot agrees with the
 * editor highlights that drop on the same edit.
 */
fun freshness(
    lastFullRun: HistoryEntry?,
    current: Map<String, String>,
    running: Boolean,
    currentSources: (Set<String>) -> Map<String, String> = { emptyMap() },
): Freshness = when {
    lastFullRun == null -> Freshness.NO_RUN
    running -> Freshness.FRESH
    lastFullRun.watched != current -> Freshness.STALE
    current.isEmpty() && lastFullRun.sources.isNotEmpty() && currentSources(lastFullRun.sources.keys) != lastFullRun.sources -> Freshness.STALE
    else -> Freshness.FRESH
}
