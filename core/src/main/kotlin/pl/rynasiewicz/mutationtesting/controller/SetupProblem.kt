package pl.rynasiewicz.mutationtesting.controller

/** One way to fix a [SetupProblem]: a shell [command] the user can copy or run in a terminal. */
data class FixAction(val label: String, val command: String)

/**
 * A setup problem an adapter reports instead of a failure the user's tests caused: the tool is installed but cannot
 * work. Adapters carry it as a message starting `BROKEN_INSTALL:` (stderr of a failed `describe`, or a `warning` event
 * of a crashed run); [parse] reads that form back. [raw] is the adapter's full text, for "Show details".
 */
data class SetupProblem(
    val code: String,
    val summary: String,
    val missing: String?,
    val detail: String?,
    val fix: List<FixAction>,
    val raw: String,
) {
    /** The one-line message of the banner and the run console: `Mutation testing can't start: <summary> (missing X)`. */
    val message: String get() = "Mutation testing can't start: $summary" + missing?.let { " (missing $it)" }.orEmpty()

    companion object {
        const val BROKEN_INSTALL = "BROKEN_INSTALL"
        /** The run-button tooltip while a problem stands. */
        const val FIX_FIRST = "Fix the setup first"

        private const val MISSING_OPEN = " (missing "
        private const val FIX_MARK = ". Fix: "
        private const val SENTENCE = ". "

        /** The problem in the first line of [lines] (or of one multi-line text) that starts with the code; null when none does. */
        fun parse(lines: List<String>): SetupProblem? {
            val text = lines.flatMap { it.lines() }
            val start = text.indexOfFirst { it.trim().startsWith("$BROKEN_INSTALL:") }.takeIf { it >= 0 } ?: return null
            var rest = text[start].trim().removePrefix("$BROKEN_INSTALL:").trim()
            val command = rest.substringAfter(FIX_MARK, "").trim().ifEmpty { null }
            rest = rest.substringBefore(FIX_MARK)
            val missing = rest.substringAfter(MISSING_OPEN, "").substringBefore(")").ifEmpty { null }
            val summary = rest.substringBefore(MISSING_OPEN).substringBefore(SENTENCE).trim()
            val detail = rest.substringAfter(if (missing != null) ")" else summary, "").removePrefix(".").trim().ifEmpty { null }
            val fix = command?.let { listOf(FixAction("Reinstall dependencies", it)) }.orEmpty()
            return SetupProblem(BROKEN_INSTALL, summary, missing, detail, fix, text.drop(start).joinToString("\n").trim())
        }
    }
}
