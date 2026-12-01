package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.config.Workspace

/**
 * How much of the target a run covers, with only the arguments that mode can use, so a flag combination a mode
 * ignores cannot be written.
 */
sealed interface RunMode {
    /**
     * Every file of the target. [reuse] asks to skip files whose inputs are unchanged since the last full run;
     * [closures] are the import-closure digests stored with the run, by default the [reuse] request's.
     */
    data class Full(
        val sampleSize: Int? = null,
        val reuse: ReuseRequest? = null,
        val closures: Map<String, String>? = reuse?.let { ReuseInputs.closures(it.files) },
    ) : RunMode

    /** A chosen part of the target (Rerun Failed, a survivor run): stored as a subset, never reused, never reusing. */
    data class Subset(val sampleSize: Int? = null) : RunMode

    /**
     * Only the lines [changed] against a base; stored as a subset. [related] maps changed tests to the sources they
     * exercise. A Diff run never samples, reuses or stores import closures.
     */
    data class Diff(val changed: ChangedLines, val related: RelatedSources? = null) : RunMode
}

/** One run for [MutationRunController.run]: what to run ([workspace], [target], [context], [mode]) and what to record with it. */
data class RunSpec(
    val workspace: Workspace,
    val target: String,
    val context: RunContext,
    val mode: RunMode = RunMode.Full(),
    val testsRestricted: Boolean = false,
    val fingerprint: RunFingerprint? = null,
    val usedTests: Map<String, List<String>>? = null,
    val narrowed: Boolean = testsRestricted,
    /** The version `describe` reported; defaults to the fingerprint's. A diff run that skipped `describe` passes it explicitly. */
    val adapterVersion: String? = fingerprint?.keys?.get(AdapterDescription.ADAPTER_VERSION),
)
