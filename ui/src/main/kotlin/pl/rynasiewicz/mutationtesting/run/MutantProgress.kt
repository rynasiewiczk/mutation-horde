package pl.rynasiewicz.mutationtesting.run

/** The mutant run.sh reports as running; [total] is null until dart_mutant has said how many it selected. */
data class MutantProgress(val current: Int, val total: Int?)

private val PROGRESS = Regex("""^mutant (\d+)/(\d+|\?) running""")

fun parseMutantProgress(line: String): MutantProgress? {
    val match = PROGRESS.find(line.trim()) ?: return null
    val (current, total) = match.destructured
    return MutantProgress(current.toInt(), total.toIntOrNull())
}
