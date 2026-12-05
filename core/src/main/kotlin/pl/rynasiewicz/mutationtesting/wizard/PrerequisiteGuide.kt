package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.run.ExecutionPolicy
import pl.rynasiewicz.mutationtesting.config.Os
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The wizard's prerequisite step: one row per prerequisite per checked workspace, with the actions the
 * descriptor's `install` allows. Warn only: nothing here blocks the wizard.
 */
class PrerequisiteGuide(
    private val workspaces: List<Workspace>,
    private val os: Os = Os.current(),
    private val probe: VersionProbe = VersionProbe.process(),
    private val trusted: () -> Boolean,
    private val runner: InstallRunner = InstallRunner.process(),
) {
    /** A checked workspace that has a bundled descriptor. */
    data class Workspace(val name: String, val root: Path, val descriptor: AdapterDescriptor)

    /** Run is offered; [disabledReason] is null when it may be pressed. */
    data class RunAction(val enabled: Boolean, val disabledReason: String?)

    /** [command] is the expanded install argv for the guide's OS, empty when the descriptor gives none. */
    data class Row(
        val workspace: Workspace,
        val result: PrerequisiteCheck.Result,
        val docs: String?,
        val command: List<String>,
        val run: RunAction?,
        /** What the last Run reported: exit code and stderr tail, timeout or error; null when it succeeded or never ran. */
        val runMessage: String? = null,
        /** True while this row is being probed again, so [status] is stale. */
        val checking: Boolean = false,
    ) {
        val status: PrerequisiteCheck.Status get() = result.status

        /**
         * The text Copy command puts on the clipboard and the Run confirmation shows; arguments containing
         * whitespace are double-quoted so a pasted command splits the same way. Null when there is nothing to copy.
         */
        val copyText: String? get() = command.takeIf { it.isNotEmpty() }?.joinToString(" ") { if (it.any(Char::isWhitespace)) "\"$it\"" else it }
    }

    /** Replaced whole, from the background task that probes; read from any thread, e.g. the EDT. */
    @Volatile
    var rows: List<Row> = check()
        private set

    /** Non-null while any row is MISSING or TOO_OLD, or a tool version is outside its supported range. */
    val warning: String?
        get() {
            val bad = rows.filter { it.status in setOf(PrerequisiteCheck.Status.MISSING, PrerequisiteCheck.Status.TOO_OLD, PrerequisiteCheck.Status.UNSUPPORTED) }
            val outsideRange = rows.filter { it.status == PrerequisiteCheck.Status.OK && it.result.warning != null }
            val parts = listOfNotNull(
                bad.takeIf { it.isNotEmpty() }?.let { missing ->
                    "${missing.size} prerequisite(s) missing, too old or unsupported: " +
                        missing.joinToString(", ") { "${it.workspace.name}: ${it.result.prerequisite.description}" } +
                        ". The configuration can still be written; install or update them before running."
                },
                outsideRange.takeIf { it.isNotEmpty() }?.let { rows ->
                    "${rows.size} tool version(s) outside the supported range: " +
                        rows.joinToString(", ") { "${it.workspace.name}: ${it.result.prerequisite.description} ${it.result.found} (${it.result.warning})" } +
                        ". This never blocks a run, but the adapter is not tested with it."
                },
            )
            return parts.takeIf { it.isNotEmpty() }?.joinToString(" ")
        }

    private val inFlight = AtomicBoolean(false)

    /** Re-probes every row; earlier Run messages are dropped. */
    fun recheck() {
        val before = rows
        rows = before.map { it.copy(checking = true) }
        rows = try {
            check()
        } catch (e: Exception) {
            rows = before
            throw e
        }
    }

    /**
     * Runs [row]'s install command in its workspace root under the setup timeout, then re-checks that
     * row. Blocking: the caller runs it in the background. False when refused: the row offers no Run
     * (not `runBy: wizard`, or no command), or another Run is in flight.
     */
    fun run(row: Row): Boolean {
        if (row.run == null || row.command.isEmpty()) return false
        if (!inFlight.compareAndSet(false, true)) return false
        try {
            if (!trusted()) {
                replace(row, row.copy(runMessage = ExecutionPolicy.refusal(ExecutionPolicy.Reason.SETUP_COMMAND)))
                return true
            }
            replace(row, row.copy(checking = true))
            val message = try {
                when (val outcome = runner.run(row.command, row.workspace.root, Duration.ofSeconds(TIMEOUT_SECONDS.toLong()))) {
                    is InstallRunner.Outcome.TimedOut -> "${row.copyText} timed out after $TIMEOUT_SECONDS s and was stopped"
                    is InstallRunner.Outcome.Exited -> if (outcome.exitCode == 0) null else failed(row, outcome)
                }
            } catch (e: Exception) {
                "${row.copyText} could not run: ${e.message ?: e.javaClass.simpleName}"
            }
            val fresh = try {
                PrerequisiteCheck.check(row.workspace.descriptor, row.workspace.root, os, probe, beforeSetup = true)
                    .single { it.prerequisite.id == row.result.prerequisite.id }
            } catch (e: Exception) {
                replace(row, row.copy(runMessage = "${row.copyText} could not be re-checked: ${e.message ?: e.javaClass.simpleName}"))
                return true
            }
            val shown = message ?: if (fresh.status == PrerequisiteCheck.Status.OK) {
                null
            } else {
                "${row.copyText} exited 0 but ${fresh.prerequisite.description} is still ${fresh.status}"
            }
            replace(row, row(row.workspace, fresh).copy(runMessage = shown))
            return true
        } finally {
            inFlight.set(false)
        }
    }

    private fun failed(row: Row, outcome: InstallRunner.Outcome.Exited): String {
        val tail = outcome.stderr.takeLast(STDERR_SHOWN)
        val cut = if (outcome.stderr.size > tail.size) "... ${outcome.stderr.size - tail.size} earlier lines\n" else ""
        return "${row.copyText} exited with ${outcome.exitCode}:\n" + if (tail.isEmpty()) "(no stderr)" else cut + tail.joinToString("\n")
    }

    private fun replace(old: Row, new: Row) {
        rows = rows.map {
            if (it.workspace == old.workspace && it.result.prerequisite.id == old.result.prerequisite.id) new else it
        }
    }

    private fun check(): List<Row> = workspaces.flatMap { ws ->
        PrerequisiteCheck.check(ws.descriptor, ws.root, os, probe, beforeSetup = true).map { row(ws, it) }
    }

    private fun row(ws: Workspace, result: PrerequisiteCheck.Result): Row {
        val install = result.prerequisite.install
        val run = if (install?.runBy == RunBy.WIZARD) {
            if (trusted()) RunAction(true, null) else RunAction(false, ExecutionPolicy.refusal(ExecutionPolicy.Reason.SETUP_COMMAND))
        } else {
            null
        }
        return Row(ws, result, install?.docs, ws.descriptor.installCommand(result.prerequisite, ws.root, os), run)
    }

    companion object {
        const val HEADER = "Tools each workspace needs before mutation testing can run. Missing ones only warn: you can still finish."
        const val NO_ROWS = "No prerequisites to check"
        const val ALL_FOUND = "All prerequisites found"

        /** The plain-words status shared by this step and the setup summary; never the enum name. */
        fun statusLabel(status: PrerequisiteCheck.Status, version: String?, minVersion: String?): String = when (status) {
            PrerequisiteCheck.Status.OK -> if (version != null) "Installed $version" else "Installed"
            PrerequisiteCheck.Status.MISSING -> "Not found"
            PrerequisiteCheck.Status.TOO_OLD -> if (minVersion != null) "Too old (need ≥ $minVersion)" else "Too old"
            PrerequisiteCheck.Status.WILL_RUN_IN_SETUP -> "Created during setup"
            PrerequisiteCheck.Status.UNSUPPORTED -> if (version != null) "Unsupported version $version" else "Unsupported version"
        }

        fun statusLabel(result: PrerequisiteCheck.Result): String {
            val minVersion = when (val p = result.prerequisite) {
                is Prerequisite.Tool -> p.minVersion
                is Prerequisite.BuildFileContains -> p.minVersion
                else -> null
            }
            val supported = when (val p = result.prerequisite) {
                is Prerequisite.Tool -> p.supported
                is Prerequisite.BuildFileContains -> p.supported
                else -> null
            }
            val label = statusLabel(result.status, result.found, minVersion)
            return when {
                result.status == PrerequisiteCheck.Status.UNSUPPORTED && supported != null -> "$label (need ${supported.label})"
                else -> label + (result.warning?.let { " ($it)" } ?: "")
            }
        }

        /** Text above the table: the empty state or the all-found note; null when some row needs attention. */
        fun summary(rows: List<Row>): String? = when {
            rows.isEmpty() -> NO_ROWS
            rows.all { it.status == PrerequisiteCheck.Status.OK && it.result.warning == null } -> ALL_FOUND
            else -> null
        }

        /** The selected row's message with a label saying what it is; empty when there is nothing to say. */
        fun details(row: Row): String = when {
            row.runMessage != null -> "Last run: ${row.runMessage}"
            row.result.detail != null -> "Details: ${row.result.detail}"
            row.result.warning != null -> "Warning: ${row.result.found} is ${row.result.warning}. It may still work, so runs are not blocked."
            row.result.hint.isNotBlank() -> "How to fix: ${row.result.hint}"
            else -> ""
        }

        private const val TIMEOUT_SECONDS = WizardVerification.SETUP_TIMEOUT_SECONDS
        private const val STDERR_SHOWN = 20
    }
}
