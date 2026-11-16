package pl.rynasiewicz.mutationtesting.history

import pl.rynasiewicz.mutationtesting.controller.FileMutant
import java.security.MessageDigest

/** A mutant's identity across runs; [stable] is false when it could only be keyed by position. */
data class MutantKey(val key: String, val stable: Boolean)

/**
 * Mutant identity that survives edits elsewhere in the file. With `stableIds` the adapter's id is used
 * verbatim (`id:<id>`). Otherwise the key is `v1:file|mutator|replacement|hash|ordinal`, where `hash` is the
 * first 16 hex characters of SHA-256 over the original line, CRLF read as LF and trimmed (internal spacing
 * counts), and `ordinal` counts earlier mutants in the same file, in report order, with the same
 * `file|mutator|replacement|hash`, so identical lines at different places stay apart.
 * When the line cannot be read from the report's source text the key is the position
 * (`v1:at:file:line:col|mutator|replacement`) and is marked unstable.
 */
object MutantKeys {
    /** Bumped when the composite key changes, so stored keys can be migrated explicitly. */
    const val VERSION = "v1"

    /** Leading SHA-256 bytes kept in the line hash: 8 bytes is 16 hex characters. */
    private const val HASH_BYTES = Long.SIZE_BYTES

    /** Keys in the order of [mutants]; [sources] maps a report file key to its source text. */
    fun compute(mutants: List<FileMutant>, sources: Map<String, String>, stableIds: Boolean): List<MutantKey> {
        if (stableIds) return mutants.map { MutantKey("id:${it.mutant.id}", true) }
        val lines = HashMap<String, List<String>?>()
        val seen = HashMap<String, Int>()
        return mutants.map { fm ->
            val m = fm.mutant
            val text = lines.getOrPut(fm.file) { sources[fm.file]?.replace("\r\n", "\n")?.split('\n') }
                ?.getOrNull(m.location.start.line - 1)
            val replacement = m.replacement.orEmpty()
            if (text == null) {
                val l = m.location.start
                MutantKey("$VERSION:at:${fm.file}:${l.line}:${l.column}|${m.mutatorName}|$replacement", false)
            } else {
                val prefix = "$VERSION:${fm.file}|${m.mutatorName}|$replacement|${hash(text.trim())}"
                val ordinal = seen.merge(prefix, 1, Int::plus)!! - 1
                MutantKey("$prefix|$ordinal", true)
            }
        }
    }

    private fun hash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).take(HASH_BYTES).joinToString("") { "%02x".format(it) }
}
