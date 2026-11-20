package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.config.ConfigJson
import java.nio.file.Files
import java.nio.file.Path

/**
 * The lines a diff run mutates: workspace-relative file (forward slashes) to new-side line ranges.
 * Pure: diff text in, ranges out; running git is the caller's job. Diff mode scopes to added and
 * modified lines only, so a deleted-only hunk contributes nothing.
 */
data class ChangedLines(val files: Map<String, List<IntRange>>, val outside: Int = 0) {
    /** True when no line changed; the run is skipped with [NOTHING_CHANGED]. */
    val isEmpty: Boolean get() = files.values.all { it.isEmpty() }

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
        return ChangedLines(kept)
    }

    operator fun plus(other: ChangedLines): ChangedLines {
        val merged = LinkedHashMap<String, List<IntRange>>(files)
        other.files.forEach { (file, ranges) -> merged[file] = merge((merged[file] ?: emptyList()) + ranges) }
        return ChangedLines(merged)
    }

    companion object {
        const val NOTHING_CHANGED = "nothing changed"
        const val ONLY_TESTS_CHANGED = "only tests changed: no mutants on changed lines (no coverage claimed)"

        /** The one sentence the IDE and the CLI show for a skipped diff run; [reason] is [NOTHING_CHANGED] or [ONLY_TESTS_CHANGED]. */
        fun skipSentence(reason: String, target: String, base: String, outside: Int = 0): String =
            (if (reason == ONLY_TESTS_CHANGED) "Only tests changed since $base; no mutants on changed lines."
            else "No changed lines in ${target.ifBlank { "the workspace" }} since $base; nothing to mutate.") +
                if (outside > 0) " ($outside ${if (outside == 1) "file" else "files"} changed outside this workspace)" else ""

        private val HUNK = Regex("""^@@ -\S+ \+(\d+)(?:,(\d+))? @@""")

        /**
         * Parses `git diff --unified=0 --no-prefix` output (paths carry no `a/` or `b/`); renamed files appear
         * under their new path, binary files are skipped.
         */
        fun parseDiff(diff: String): ChangedLines {
            val result = LinkedHashMap<String, MutableList<IntRange>>()
            var current: String? = null
            // A "+++ " line is a file header only before the file's first hunk; below it, it is an added line.
            var inHeader = true
            for (raw in diff.split('\n')) {
                val line = raw.removeSuffix("\r")
                when {
                    line.startsWith("diff --git ") -> {
                        current = null
                        inHeader = true
                    }
                    line.startsWith("Binary files ") || line.startsWith("GIT binary patch") -> current = null
                    inHeader && line.startsWith("+++ ") -> current = line.substring(4).substringBefore('\t').takeIf { it != "/dev/null" }
                    line.startsWith("@@ ") -> {
                        inHeader = false
                        val file = current
                        val match = HUNK.find(line)
                        if (file != null && match != null) {
                            val start = match.groupValues[1].toInt()
                            val count = match.groupValues[2].ifEmpty { "1" }.toInt()
                            if (count > 0) result.getOrPut(file) { mutableListOf() }.add(start until start + count)
                        }
                    }
                }
            }
            return ChangedLines(result.mapValues { merge(it.value) })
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
