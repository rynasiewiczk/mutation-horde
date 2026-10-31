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

    /** Every regular file at or below the workspace path [target], with a content hash each. */
    fun hashUnder(root: Path, target: String): Map<String, String> {
        val base = if (target.isEmpty()) root else root.resolve(target)
        if (!Files.exists(base)) return emptyMap()
        return Files.walk(base).use { paths -> paths.filter(Files::isRegularFile).toList() }
            .associate { root.relativize(it).joinToString("/") to hash(Files.readAllBytes(it)) }
    }

    fun hash(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/**
 * Whether a target's last full run still describes the code: stale once a watched file's content
 * differs from what it was when that run started (an mtime change alone does not count). While the
 * target runs, the tool's own in-place edits never make it stale.
 */
fun freshness(lastFullRun: HistoryEntry?, current: Map<String, String>, running: Boolean): Freshness = when {
    lastFullRun == null -> Freshness.NO_RUN
    running -> Freshness.FRESH
    lastFullRun.watched != current -> Freshness.STALE
    else -> Freshness.FRESH
}
