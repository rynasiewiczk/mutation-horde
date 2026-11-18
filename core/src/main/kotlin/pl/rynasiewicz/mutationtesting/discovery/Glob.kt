package pl.rynasiewicz.mutationtesting.discovery

/**
 * Glob matching on workspace-relative `/` paths, case-sensitive on every OS (the default file
 * system's matcher ignores case on Windows). Supports `**` as a whole segment, `*`, `?`, `{a,b}` and
 * `[a-z]` / `[!a-z]`.
 */
object Glob {
    private const val ANY_DIRECTORIES = "**"
    private const val SEPARATOR = '/'
    private val WILDCARDS = setOf('*', '?', '[', '{')

    fun matches(glob: String, path: String): Boolean = segments(glob.split(SEPARATOR), 0, path.split(SEPARATOR), 0)

    /** The literal directory before the first wildcard segment: `lib` for `lib/**/*.dart`. */
    fun fixedPrefix(glob: String): String {
        val parts = glob.split(SEPARATOR)
        val firstWild = parts.indexOfFirst { part -> part.any { it in WILDCARDS } }
        return parts.take(if (firstWild < 0) parts.size - 1 else firstWild).joinToString(SEPARATOR.toString())
    }

    /** Whether some path strictly below [dir] (`""` for the root) could match [glob], so a walk can skip the rest. */
    fun couldMatchBelow(glob: String, dir: String): Boolean =
        below(glob.split(SEPARATOR), 0, if (dir.isEmpty()) emptyList() else dir.split(SEPARATOR), 0)

    private fun below(glob: List<String>, gi: Int, dir: List<String>, di: Int): Boolean = when {
        di == dir.size -> gi < glob.size
        gi == glob.size -> false
        glob[gi] == ANY_DIRECTORIES -> true
        else -> segment(glob[gi], 0, dir[di], 0) && below(glob, gi + 1, dir, di + 1)
    }

    private fun segments(glob: List<String>, gi: Int, path: List<String>, pi: Int): Boolean = when {
        gi == glob.size -> pi == path.size
        glob[gi] == ANY_DIRECTORIES -> (pi..path.size).any { segments(glob, gi + 1, path, it) }
        else -> pi < path.size && segment(glob[gi], 0, path[pi], 0) && segments(glob, gi + 1, path, pi + 1)
    }

    private fun segment(glob: String, gi: Int, name: String, ni: Int): Boolean {
        if (gi == glob.length) return ni == name.length
        return when (glob[gi]) {
            '*' -> (ni..name.length).any { segment(glob, gi + 1, name, it) }
            '?' -> ni < name.length && segment(glob, gi + 1, name, ni + 1)
            '{' -> {
                val close = glob.indexOf('}', gi)
                if (close < 0) return literal(glob, gi, name, ni)
                val rest = glob.substring(close + 1)
                glob.substring(gi + 1, close).split(',').any { segment(it + rest, 0, name, ni) }
            }
            '[' -> {
                val close = glob.indexOf(']', gi + 1)
                if (close < 0) return literal(glob, gi, name, ni)
                ni < name.length && inClass(glob.substring(gi + 1, close), name[ni]) && segment(glob, close + 1, name, ni + 1)
            }
            else -> literal(glob, gi, name, ni)
        }
    }

    private fun literal(glob: String, gi: Int, name: String, ni: Int) =
        ni < name.length && glob[gi] == name[ni] && segment(glob, gi + 1, name, ni + 1)

    private fun inClass(spec: String, c: Char): Boolean {
        val negated = spec.startsWith('!')
        val body = if (negated) spec.substring(1) else spec
        var i = 0
        var found = false
        while (i < body.length) {
            val low = body[i++]
            val high = if (i + 1 < body.length && body[i] == '-') body[++i].also { i++ } else low
            if (c in low..high) found = true
        }
        return found != negated
    }
}
