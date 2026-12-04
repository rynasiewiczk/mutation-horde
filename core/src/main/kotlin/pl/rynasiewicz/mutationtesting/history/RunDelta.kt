package pl.rynasiewicz.mutationtesting.history

/**
 * What changed between two stored runs of one target: the mutants newly survived and newly killed, over the
 * keys both runs hold. [overlapOnly] is set when either run was sampled or a subset rerun, so the counts
 * cover only part of the target.
 */
data class RunDelta(
    val newlySurvivedKeys: Set<String>,
    val newlyKilledKeys: Set<String>,
    val overlapOnly: Boolean,
) {
    /** "1 newly survived · 2 newly killed", zero counts omitted; null when nothing changed. */
    val text: String?
        get() = listOfNotNull(
            "${newlySurvivedKeys.size} newly survived".takeIf { newlySurvivedKeys.isNotEmpty() },
            "${newlyKilledKeys.size} newly killed".takeIf { newlyKilledKeys.isNotEmpty() },
        ).takeIf { it.isNotEmpty() }?.joinToString(" · ")?.let { if (overlapOnly) "$it (overlap only)" else it }

    companion object {
        private val HistoryEntry.narrowedTests: Boolean get() = narrowed ?: testsRestricted

        /**
         * The delta from [older] to [newer]; null when there is no older run, or either is an audit, not comparable or
         * user-narrowed run (fewer tests leave more mutants surviving, which is no change in the code).
         */
        fun between(older: HistoryEntry?, newer: HistoryEntry): RunDelta? {
            if (older == null || older.audit || newer.audit || !older.comparable || !newer.comparable) return null
            if (older.narrowedTests || newer.narrowedTests) return null
            val changes = HistoryStore.changes(older, newer)
            return RunDelta(
                newlySurvivedKeys = changes.filterValues { it == Change.NEWLY_SURVIVED }.keys,
                newlyKilledKeys = changes.filterValues { it == Change.NEWLY_KILLED }.keys,
                overlapOnly = older.sampled || newer.sampled || older.subset || newer.subset,
            )
        }

        /**
         * The delta search for [newer]: the nearest older run of its target, sampled runs skipped, the search stopping at
         * the first run that cannot be a baseline (a [SkippedRow] between the two runs, an adapter or tool version change).
         * A sampled run may be [newer] (the delta covers the overlap) but is never the older run.
         */
        fun find(entries: List<HistoryEntry>, skipped: List<SkippedRow>, newer: HistoryEntry): DeltaOutcome {
            val at = entries.indexOfFirst { it.runId == newer.runId }
            if (at < 0) return DeltaOutcome.NoBaseline
            for (candidate in entries.drop(at + 1)) {
                if (candidate.target != newer.target || candidate.audit) continue
                if (skipped.any { it.atMillis > candidate.finishedAtMillis && it.atMillis < newer.finishedAtMillis }) return DeltaOutcome.FreshBaseline
                if (candidate.sampled) continue
                BaselineRules.resetReason(candidate, newer)?.let { return DeltaOutcome.Reset(it) }
                return DeltaOutcome.Found(candidate, between(candidate, newer))
            }
            return DeltaOutcome.NoBaseline
        }

        /** The next older run of [newer]'s target in [entries] (newest first), audit runs aside. */
        fun previous(entries: List<HistoryEntry>, newer: HistoryEntry): HistoryEntry? {
            val at = entries.indexOfFirst { it.runId == newer.runId }
            if (at < 0) return null
            return entries.drop(at + 1).firstOrNull { it.target == newer.target && !it.audit }
        }
    }
}
