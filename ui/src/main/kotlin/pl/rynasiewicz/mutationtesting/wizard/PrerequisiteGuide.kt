package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.config.Os
import java.nio.file.Path

/**
 * The wizard's prerequisite step: one row per prerequisite per checked workspace, with the actions the
 * descriptor's `install` allows. Warn only: nothing here blocks the wizard.
 */
class PrerequisiteGuide(
    private val workspaces: List<Workspace>,
    private val os: Os = Os.current(),
    private val probe: VersionProbe = VersionProbe.process(),
    private val trusted: () -> Boolean,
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
    ) {
        val status: PrerequisiteCheck.Status get() = result.status

        /** The text Copy command puts on the clipboard; null when there is nothing to copy. */
        val copyText: String? get() = command.takeIf { it.isNotEmpty() }?.joinToString(" ")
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
    }
}
