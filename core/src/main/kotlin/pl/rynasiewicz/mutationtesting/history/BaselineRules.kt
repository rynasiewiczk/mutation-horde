package pl.rynasiewicz.mutationtesting.history

import pl.rynasiewicz.mutationtesting.controller.AdapterDescription

/**
 * A History row that could not be used as a run: why, and when it was written, so the delta search can tell what it hides.
 * [target] and [runId] are the row's own when they could still be read; null (an unparseable row) hides every target. A CORRUPT row's
 * time is its file's modification time, which a checkout or copy changes.
 */
data class SkippedRow(val kind: Kind, val atMillis: Long, val notice: String, val target: String? = null, val runId: String? = null) {
    enum class Kind {
        /** Unparseable: its target is unknown, so it blocks any delta that would reach across it. */
        CORRUPT,
        /** Written by a newer plugin: stays on disk untouched, neither retention-counted nor a baseline. */
        NEWER_PLUGIN,
        /** Could not be migrated to the current key version: discarded, a fresh baseline is taken. */
        UNMIGRATABLE,
    }
}

/** ADR 0032 History rules, as pure functions of two entries. */
object BaselineRules {
    /** The newest [HistoryEntry] format this plugin reads; a row with a higher `entryVersion` is skipped, never rewritten. */
    const val ENTRY_VERSION = 1

    private val VERSION_KEYS = listOf(AdapterDescription.ADAPTER_VERSION, AdapterDescription.TOOL_VERSION)

    /**
     * Why the Newly survived delta from [older] to [newer] is reset, or null when it carries on: the tool version changed,
     * or the adapter version changed (any change, except for a `stableIds` adapter where only a major change counts).
     * Two entries without a fingerprint have nothing to compare, so no reset; a fingerprint on one side only is a reset,
     * since the versions may have changed in between.
     */
    fun resetReason(older: HistoryEntry, newer: HistoryEntry): String? {
        val a = older.fingerprint?.keys
        val b = newer.fingerprint?.keys
        if (a == null && b == null) return null
        if (a == null || b == null) return "adapter version not recorded on one run"
        val toolBefore = a[AdapterDescription.TOOL_VERSION]
        val toolNow = b[AdapterDescription.TOOL_VERSION]
        if (toolBefore != toolNow) return "tool ${toolBefore ?: "?"} → ${toolNow ?: "?"}"
        val before = a[AdapterDescription.ADAPTER_VERSION]
        val now = b[AdapterDescription.ADAPTER_VERSION]
        if (before == now) return null
        val stable = older.stableIds && newer.stableIds
        if (stable && major(before) == major(now) && major(now) != null) return null
        return "adapter ${before ?: "?"} → ${now ?: "?"}"
    }

    /**
     * Reuse carries verdicts, not only ids, so it is refused on any adapter or tool version change (the run fingerprint
     * compares the described versions exactly), including the minor ones that do not reset the delta.
     */
    fun reuseRefused(older: HistoryEntry, newer: HistoryEntry): Boolean {
        val a = older.fingerprint?.keys ?: return false
        val b = newer.fingerprint?.keys ?: return false
        return VERSION_KEYS.any { a[it] != b[it] }
    }

    private fun major(version: String?): Int? = version?.substringBefore('.')?.toIntOrNull()

    /** A `--sample N`, `--sample=N` or `${sample}` argument in the run command or the extra arguments marks a sampled run. */
    fun sampledByArgs(argv: List<String>): Boolean =
        argv.any { it == "--sample" || it.startsWith("--sample=") || it.contains("\${sample}") }

    /** The N of a raw `--sample N` / `--sample=N` argument (a count per file for dart_mutant); null when absent or still a placeholder. */
    fun sampleFromArgv(argv: List<String>?): Int? {
        val list = argv ?: return null
        val at = list.indexOf("--sample")
        return if (at >= 0) list.getOrNull(at + 1)?.toIntOrNull()
        else list.firstOrNull { it.startsWith("--sample=") }?.substringAfter('=')?.toIntOrNull()
    }
}

/** What the Newly survived search for a run found. */
sealed interface DeltaOutcome {
    data class Found(val older: HistoryEntry, val delta: RunDelta?) : DeltaOutcome
    /** No older run of the target to compare with. */
    data object NoBaseline : DeltaOutcome
    /** The adapter or tool changed since the nearest older run: "no newly survived count: adapter version changed". */
    data class Reset(val reason: String) : DeltaOutcome
    /** A row between the runs was discarded or unreadable: no delta, "fresh baseline". */
    data object FreshBaseline : DeltaOutcome
}

/** The line the console and the Survivors title show for this outcome; null when there is nothing to say. */
val DeltaOutcome.text: String?
    get() = when (this) {
        is DeltaOutcome.Found -> delta?.text
        DeltaOutcome.NoBaseline -> null
        is DeltaOutcome.Reset -> "no newly survived count: ${reason.substringBefore(' ')} version changed"
        DeltaOutcome.FreshBaseline -> "no newly survived count: fresh baseline, a history row was discarded"
    }
