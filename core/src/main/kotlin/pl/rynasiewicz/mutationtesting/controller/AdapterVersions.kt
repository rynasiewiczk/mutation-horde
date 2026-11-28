package pl.rynasiewicz.mutationtesting.controller

/**
 * The `adapter.minAdapterVersion` check: a descriptor that needs an adapter feature names the first
 * version that has it, and `describe` reports the version the workspace actually runs. Pure.
 */
object AdapterVersions {
    /**
     * Why [reported] is not enough for [required], or null when it is. A version `describe` did not report
     * (null, blank or untracked) fails: an adapter that predates the field cannot be newer than the one that added it.
     */
    fun problem(required: String, reported: String?): String? {
        val actual = reported?.trim()?.takeIf { it.isNotEmpty() && it != AdapterDescription.UNTRACKED }
            ?: return "the adapter reports no version, but this workspace needs adapter $required or newer; update the adapter"
        if (compare(actual, required) >= 0) return null
        return "the adapter is version $actual, but this workspace needs adapter $required or newer; update the adapter"
    }

    /** Orders dotted versions segment by segment as numbers (`1.10.0` after `1.9.0`); a missing segment counts as 0 and a suffix such as `-SNAPSHOT` is ignored. */
    fun compare(a: String, b: String): Int {
        val left = segments(a)
        val right = segments(b)
        for (i in 0 until maxOf(left.size, right.size)) {
            val order = left.getOrElse(i) { 0L }.compareTo(right.getOrElse(i) { 0L })
            if (order != 0) return order
        }
        return 0
    }

    private fun segments(version: String): List<Long> =
        version.substringBefore('-').substringBefore('+').split('.').map { part -> part.takeWhile(Char::isDigit).toLongOrNull() ?: 0L }
}
