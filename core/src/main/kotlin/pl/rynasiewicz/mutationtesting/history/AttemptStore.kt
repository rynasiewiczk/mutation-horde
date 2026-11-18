package pl.rynasiewicz.mutationtesting.history

import com.fasterxml.jackson.core.type.TypeReference
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.controller.ControllerRun
import pl.rynasiewicz.mutationtesting.controller.PartialReason
import pl.rynasiewicz.mutationtesting.controller.RunOutcome
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.Locale

/** A run of [target] that produced no score, and why — so the Explorer never shows it as "not run". */
data class Attempt(val target: String = "", val finishedAtMillis: Long = 0, val summary: String = "")

/**
 * The newest unscored run per target, beside the history under `storage.reports`. History itself
 * stays results-only; this file only explains why a target that was run still has no score.
 */
class AttemptStore(private val dir: Path, private val workspace: String, private val now: () -> Instant = Instant::now) {
    private val file get() = dir.resolve("$workspace$SUFFIX")

    fun load(): Map<String, Attempt> = runCatching {
        if (!Files.isRegularFile(file)) emptyMap() else ConfigJson.mapper.readValue(file.toFile(), TYPE)
    }.getOrDefault(emptyMap())

    fun record(target: String, summary: String) {
        Files.createDirectories(dir)
        val all = load() + (target to Attempt(target, now().toEpochMilli(), summary))
        Files.write(file, ConfigJson.mapper.writeValueAsBytes(all))
    }

    companion object {
        const val SUFFIX = ".attempts.json"
        private val TYPE = object : TypeReference<Map<String, Attempt>>() {}

        /** Why [run] left no score, as the Explorer shows it; null when it was stored or never started. */
        fun summary(run: ControllerRun): String? {
            if (run.record is RecordResult.Stored) return null
            val mutants = run.reconciled?.mutants?.size ?: 0
            val why = when (val outcome = run.run.outcome) {
                is RunOutcome.Partial -> outcome.reason.text() + ", no report"
                is RunOutcome.PrepareFailed -> "prepare exited with code ${outcome.exitCode}"
                is RunOutcome.Finished -> (run.record as? RecordResult.Skipped)?.reason ?: "not stored"
                else -> return null
            }
            return "no score: $mutants mutants, $why"
        }

        private fun PartialReason.text() = when (this) {
            PartialReason.CRASHED -> "adapter failed"
            else -> name.lowercase(Locale.ROOT).replace('_', ' ')
        }
    }
}
