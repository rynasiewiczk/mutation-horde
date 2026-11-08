package pl.rynasiewicz.mutationtesting.wizard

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
    ) {
        val status: PrerequisiteCheck.Status get() = result.status

        /**
         * The text Copy command puts on the clipboard and the Run confirmation shows; arguments containing
         * whitespace are double-quoted so a pasted command splits the same way. Null when there is nothing to copy.
         */
        val copyText: String? get() = command.takeIf { it.isNotEmpty() }?.joinToString(" ") { if (it.any(Char::isWhitespace)) "\"$it\"" else it }
    }

    var rows: List<Row> = check()
        private set

    /** Non-null while any row is MISSING or TOO_OLD. */
    val warning: String?
        get() {
            val bad = rows.filter { it.status == PrerequisiteCheck.Status.MISSING || it.status == PrerequisiteCheck.Status.TOO_OLD }
            if (bad.isEmpty()) return null
            return "${bad.size} prerequisite(s) missing or too old: " +
                bad.joinToString(", ") { "${it.workspace.name}: ${it.result.prerequisite.description}" } +
                ". The configuration can still be written; runs fail until they are installed."
        }

    private val inFlight = AtomicBoolean(false)

    /** Re-probes every row; earlier Run messages are dropped. */
    fun recheck() {
        rows = check()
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
                replace(row, row.copy(runMessage = UNTRUSTED))
                return true
            }
            val message = try {
                when (val outcome = runner.run(row.command, row.workspace.root, Duration.ofSeconds(TIMEOUT_SECONDS.toLong()))) {
                    is InstallRunner.Outcome.TimedOut -> "${row.copyText} timed out after $TIMEOUT_SECONDS s and was stopped"
                    is InstallRunner.Outcome.Exited -> if (outcome.exitCode == 0) null else failed(row, outcome)
                }
            } catch (e: Exception) {
                "${row.copyText} could not run: ${e.message ?: e.javaClass.simpleName}"
            }
            val fresh = PrerequisiteCheck.check(row.workspace.descriptor, row.workspace.root, os, probe, beforeSetup = true)
                .single { it.prerequisite.id == row.result.prerequisite.id }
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
            if (trusted()) RunAction(true, null) else RunAction(false, UNTRUSTED)
        } else {
            null
        }
        return Row(ws, result, install?.docs, ws.descriptor.installCommand(result.prerequisite, ws.root, os), run)
    }

    companion object {
        const val UNTRUSTED = "Trust this project to let the wizard run commands."
        private const val TIMEOUT_SECONDS = WizardVerification.SETUP_TIMEOUT_SECONDS
        private const val STDERR_SHOWN = 20
    }
}
