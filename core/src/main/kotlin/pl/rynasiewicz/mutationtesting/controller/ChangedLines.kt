package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.config.ConfigJson
import java.nio.file.Files
import java.nio.file.Path

/**
 * The lines a diff run mutates: workspace-relative file (forward slashes) to new-side line ranges.
 * Pure: diff text in, ranges out; running git is the caller's job. Diff mode mutates added and modified
 * lines only, but a file whose change leaves no new-side line (a deletion-only hunk, a deleted file) is still
 * recorded in [touchedOnly] / [deleted], so a test edit that only removes lines is not mistaken for no change.
 */
data class ChangedLines(
    val files: Map<String, List<IntRange>>,
    val outside: Int = 0,
    /** Files with a hunk of removed lines only, plus deleted files (workspace-relative). */
    val touchedOnly: Set<String> = emptySet(),
    /** Files the diff deletes; a subset of [touchedOnly]. */
    val deleted: Set<String> = emptySet(),
) {
    /** True when nothing changed at all; the run is skipped with [NOTHING_CHANGED]. */
    val isEmpty: Boolean get() = files.values.all { it.isEmpty() } && touchedOnly.isEmpty()

    /** Every file the diff touches: those with new-side lines and those with only removed lines. */
    val touched: Set<String> get() = files.filterValues { it.isNotEmpty() }.keys + touchedOnly

    /** The `MUTATION_CHANGED_LINES` file body: `{"path": [[start, end], ...]}`. */
    fun toJson(): String {
        val root = ConfigJson.mapper.createObjectNode()
        files.toSortedMap().forEach { (file, ranges) ->
            if (ranges.isEmpty()) return@forEach
            val array = root.putArray(file)
            ranges.forEach { array.addArray().add(it.first).add(it.last) }
        }
        return ConfigJson.mapper.writeValueAsString(root)
    }

    fun write(target: Path): Path {
        target.toAbsolutePath().parent?.let(Files::createDirectories)
        Files.writeString(target, toJson())
        return target
    }

    /** Whether a mutant of workspace-relative [file] spanning [location] touches a changed line. */
    fun covers(file: String, location: Location): Boolean =
        files[file].orEmpty().any { it.first <= location.end.line && location.start.line <= it.last }

    /** Keeps files under [prefix] (the workspace's repository-relative directory, `""` for the root), re-keyed relative to it. */
    fun withinPrefix(prefix: String): ChangedLines {
        val kept = LinkedHashMap<String, List<IntRange>>()
        files.forEach { (file, ranges) -> relativeTo(prefix, file)?.let { kept[it] = ranges } }
        return ChangedLines(kept, 0, touchedOnly.mapNotNull { relativeTo(prefix, it) }.toSet(), deleted.mapNotNull { relativeTo(prefix, it) }.toSet())
    }

    operator fun plus(other: ChangedLines): ChangedLines {
        val merged = LinkedHashMap<String, List<IntRange>>(files)
        other.files.forEach { (file, ranges) -> merged[file] = merge((merged[file] ?: emptyList()) + ranges) }
        return ChangedLines(merged, 0, touchedOnly + other.touchedOnly, deleted + other.deleted)
    }

    /** [files] marked as changed on every line (at most [lineCounts] lines, or all of them when unknown); a line range already there is replaced. */
    fun withWhole(files: Collection<String>, lineCounts: (String) -> Int?): ChangedLines {
        val merged = LinkedHashMap<String, List<IntRange>>(this.files)
        files.forEach { merged[it] = listOf(1..(lineCounts(it)?.takeIf { n -> n > 0 } ?: Int.MAX_VALUE)) }
        return ChangedLines(merged, outside, touchedOnly, deleted)
    }

    companion object {
        const val NOTHING_CHANGED = "nothing changed"
        const val ONLY_TESTS_CHANGED = "only tests changed: no mutants on changed lines (no coverage claimed)"

        /** Only tests changed and the adapter's related-tests capability found no source file in scope for them. */
        const val NO_SOURCE_FOUND = "only tests changed, no source file found"

        /** Tests changed and the adapter has no related-tests capability to map them to source files. */
        const val CANNOT_MAP = "only tests changed, cannot map tests to sources"

        /** Reasons of a diff run that has changed tests but no score; the CLI exits 3 on them. */
        val NO_SCORE_REASONS = setOf(NO_SOURCE_FOUND, CANNOT_MAP)

        /** The one sentence the IDE and the CLI show for a skipped diff run; [reason] is one of the constants above. */
        fun skipSentence(reason: String, target: String, base: String, outside: Int = 0): String =
            (when (reason) {
                ONLY_TESTS_CHANGED -> "Only tests changed since $base; no mutants on changed lines."
                NO_SOURCE_FOUND -> "No score: $NO_SOURCE_FOUND (changes since $base)."
                CANNOT_MAP -> "No score: $CANNOT_MAP (changes since $base)."
                else -> "No changed lines in ${target.ifBlank { "the workspace" }} since $base; nothing to mutate."
            }) + if (outside > 0) " ($outside ${if (outside == 1) "file" else "files"} changed outside this workspace)" else ""

        private val HUNK = Regex("""^@@ -\S+ \+(\d+)(?:,(\d+))? @@""")

        /**
         * Parses `git diff --unified=0 --no-prefix` output (paths carry no `a/` or `b/`); renamed files appear
         * under their new path, binary files are skipped.
         */
        fun parseDiff(diff: String): ChangedLines {
            val result = LinkedHashMap<String, MutableList<IntRange>>()
            val touchedOnly = LinkedHashSet<String>()
            val deleted = LinkedHashSet<String>()
            var current: String? = null
            var old: String? = null
            // A "+++ " line is a file header only before the file's first hunk; below it, it is an added line.
            var inHeader = true
            for (raw in diff.split('\n')) {
                val line = raw.removeSuffix("\r")
                when {
                    line.startsWith("diff --git ") -> {
                        current = null
                        old = null
                        inHeader = true
                    }
                    line.startsWith("Binary files ") || line.startsWith("GIT binary patch") -> current = null
                    inHeader && line.startsWith("--- ") -> old = line.substring(4).substringBefore('\t').takeIf { it != "/dev/null" }
                    inHeader && line.startsWith("+++ ") -> {
                        current = line.substring(4).substringBefore('\t').takeIf { it != "/dev/null" }
                        if (current == null) old?.let {
                            deleted.add(it)
                            touchedOnly.add(it)
                        }
                    }
                    line.startsWith("@@ ") -> {
                        inHeader = false
                        val file = current
                        val match = HUNK.find(line)
                        if (file != null && match != null) {
                            val start = match.groupValues[1].toInt()
                            val count = match.groupValues[2].ifEmpty { "1" }.toInt()
                            if (count > 0) result.getOrPut(file) { mutableListOf() }.add(start until start + count) else touchedOnly.add(file)
                        }
                    }
                }
            }
            return ChangedLines(result.mapValues { merge(it.value) }, 0, touchedOnly, deleted)
        }

        /** [file] relative to the directory [prefix] (both repository-relative, `/`-separated); null when it lies outside it. */
        fun relativeTo(prefix: String, file: String): String? {
            val dir = prefix.trim('/')
            val rest = if (dir.isEmpty()) file else if (file.startsWith("$dir/")) file.substring(dir.length + 1) else return null
            return rest.takeIf { it.isNotEmpty() }
        }

        /** A file git does not track yet: every line counts as changed. */
        fun untracked(file: String, lineCount: Int): ChangedLines =
            ChangedLines(if (lineCount > 0) mapOf(file to listOf(1..lineCount)) else emptyMap())

        /** Line count of [text], tolerating CRLF and a missing final newline. */
        fun countLines(text: String): Int = if (text.isEmpty()) 0 else text.count { it == '\n' } + if (text.endsWith('\n')) 0 else 1

        private fun merge(ranges: List<IntRange>): List<IntRange> {
            val out = mutableListOf<IntRange>()
            for (range in ranges.sortedBy { it.first }) {
                val last = out.lastOrNull()
                if (last != null && range.first <= last.last + 1) out[out.size - 1] = last.first..maxOf(last.last, range.last) else out.add(range)
            }
            return out
        }
    }
}
