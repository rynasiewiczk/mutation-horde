package pl.rynasiewicz.mutationtesting.console

/**
 * An Ignored mutant's statusReason split into the ignore's own reason and the rule or marker that
 * matched. The dart_mutant adapter writes it as `<reason> (ignored by <source>)` (`shim_ignore.dart`
 * `ignoredReason`); any other text is kept whole as the reason, with no source.
 */
data class IgnoreReason(val reason: String, val source: String?) {
    companion object {
        private val SHAPE = Regex("""^(.*) \(ignored by (.+)\)$""", RegexOption.DOT_MATCHES_ALL)

        fun parse(statusReason: String): IgnoreReason =
            SHAPE.matchEntire(statusReason)?.let { IgnoreReason(it.groupValues[1], it.groupValues[2]) }
                ?: IgnoreReason(statusReason, null)
    }
}
