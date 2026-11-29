package pl.rynasiewicz.mutationtesting.console

/**
 * `mutant://<report file key>[:line:column]`, 1-based, the location hint of a tree node. The key is
 * kept as the report gives it (`/` separators, spaces and `:` allowed), and only a trailing
 * `:<digits>:<digits>` is read as the position.
 */
data class MutantUrl(val file: String, val line: Int? = null, val column: Int? = null) {
    override fun toString() = SCHEME + file + if (line != null && column != null) ":$line:$column" else ""

    companion object {
        const val PROTOCOL = "mutant"
        const val SCHEME = "$PROTOCOL://"
        private val POSITION = Regex("""^(.*):(\d+):(\d+)$""")

        /** Parses what follows `mutant://`. */
        fun parse(path: String): MutantUrl {
            val match = POSITION.find(path) ?: return MutantUrl(path)
            val (file, line, column) = match.destructured
            return MutantUrl(file, line.toInt(), column.toInt())
        }
    }
}
