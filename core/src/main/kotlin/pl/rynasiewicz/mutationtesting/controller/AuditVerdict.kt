package pl.rynasiewicz.mutationtesting.controller

/**
 * What an Audit run says about the ignore covering a mutant (ADR 0027): the adapter's `auditVerdict`.
 * Enum names are the protocol values.
 */
@Suppress("EnumEntryName")
enum class AuditVerdict {
    noLongerNeeded,
    uncovered,
    inconclusive,
    stillNeeded,
    ;

    companion object {
        /** Weakest first: one survivor keeps an ignore needed, and it is no longer needed only when every mutant was killed. */
        val BY_STRENGTH: List<AuditVerdict> = listOf(noLongerNeeded, uncovered, inconclusive, stillNeeded)

        /** The protocol value [text] as a verdict, or null for an unknown one. */
        fun of(text: String): AuditVerdict? = entries.firstOrNull { it.name == text }
    }
}
