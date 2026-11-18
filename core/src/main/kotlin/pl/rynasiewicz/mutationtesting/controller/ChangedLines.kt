package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.config.ConfigJson
import java.nio.file.Files
import java.nio.file.Path

/**
 * The lines a diff run mutates: workspace-relative file (forward slashes) to new-side line ranges.
 * Pure: diff text in, ranges out; running git is the caller's job. Diff mode scopes to added and
 * modified lines only, so a deleted-only hunk contributes nothing.
 */
data class ChangedLines(val files: Map<String, List<IntRange>>) {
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

    /** Keeps files inside [workspace], re-keyed relative to it; [repoRoot] is what git paths are relative to. */
    fun withinWorkspace(repoRoot: Path, workspace: Path): ChangedLines {
        val base = workspace.toAbsolutePath().normalize()
        val kept = LinkedHashMap<String, List<IntRange>>()
        files.forEach { (file, ranges) ->
            val resolved = repoRoot.toAbsolutePath().resolve(file).normalize()
            if (resolved.startsWith(base) && resolved != base) kept[base.relativize(resolved).toString().replace('\\', '/')] = ranges
        }
        return ChangedLines(kept)
    }

    operator fun plus(other: ChangedLines): ChangedLines {
        val merged = LinkedHashMap<String, List<IntRange>>(files)
        other.files.forEach { (file, ranges) -> merged[file] = merge((merged[file] ?: emptyList()) + ranges) }
        return ChangedLines(merged)
    }

    companion object {
        const val NOTHING_CHANGED = "nothing changed"
        private val HUNK = Regex("""^@@ -\S+ \+(\d+)(?:,(\d+))? @@""")

        /** Parses `git diff --unified=0` output; renamed files appear under their new path, binary files are skipped. */
        fun parseDiff(diff: String): ChangedLines {
            val result = LinkedHashMap<String, MutableList<IntRange>>()
            var current: String? = null
            for (raw in diff.split('\n')) {
                val line = raw.removeSuffix("\r")
                when {
                    line.startsWith("diff --git ") || line.startsWith("Binary files ") || line.startsWith("GIT binary patch") -> current = null
                    line.startsWith("+++ ") -> current = line.substring(4).substringBefore('\t').takeIf { it != "/dev/null" }?.removePrefix("b/")
                    current != null -> HUNK.find(line)?.let { match ->
                        val start = match.groupValues[1].toInt()
                        val count = match.groupValues[2].ifEmpty { "1" }.toInt()
                        if (count > 0) result.getOrPut(current) { mutableListOf() }.add(start until start + count)
                    }
                }
            }
            return ChangedLines(result.mapValues { merge(it.value) })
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
