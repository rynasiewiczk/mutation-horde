package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.controller.AuditVerdict

/** One ignore's verdict per Audit run: the strongest evidence among the mutants it covers wins (ADR 0027). */
internal object AuditIgnores {
    /** A mutant of an Audit run: its [ignore] id (`auditIgnore`, null from an older adapter), [file], [line] and [verdict]. */
    data class Audited(val ignore: String?, val file: String, val line: Int, val verdict: AuditVerdict)

    /** An ignore's strongest [verdict]; [file] and [line] are those of its first mutant. */
    data class Ignore(val id: String, val file: String, val line: Int, val verdict: AuditVerdict)

    /**
     * Each ignore keyed by its id. A mutant without an id (older adapter) stands for the ignore of its own `file:line`,
     * since the report names no ignore per mutant.
     */
    fun perIgnore(mutants: List<Audited>): Map<String, Ignore> =
        mutants.groupBy { it.ignore ?: "${it.file}:${it.line}" }.mapValues { (id, group) ->
            val first = group.first()
            Ignore(id, first.file, first.line, group.maxBy { AuditVerdict.BY_STRENGTH.indexOf(it.verdict) }.verdict)
        }
}
