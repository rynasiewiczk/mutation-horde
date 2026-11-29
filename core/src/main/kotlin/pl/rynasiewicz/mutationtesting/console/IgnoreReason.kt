package pl.rynasiewicz.mutationtesting.console

/**
 * An Ignored mutant's statusReason split into the ignore's own reason and the rule or marker that
 * matched. The dart_mutant adapter writes it as `<reason> (ignored by <source>)` (`shim_ignore.dart`
 * `ignoredReason`); any other text is kept whole as the reason, with no source.
 */
data class IgnoreReason(val reason: String, val source: String?) {
    companion object {
        private const val BY = " (ignored by "
        private const val CLOSE = ")"

        fun parse(statusReason: String): IgnoreReason {
            val at = statusReason.lastIndexOf(BY)
            if (at < 0 || !statusReason.endsWith(CLOSE)) return IgnoreReason(statusReason, null)
            val source = statusReason.substring(at + BY.length, statusReason.length - CLOSE.length)
            return if (source.isEmpty()) IgnoreReason(statusReason, null) else IgnoreReason(statusReason.substring(0, at), source)
        }
    }
}
