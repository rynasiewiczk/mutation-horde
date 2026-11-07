package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.AdapterEvent
import pl.rynasiewicz.mutationtesting.controller.CaptureOutcome
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.DescribeRejected
import pl.rynasiewicz.mutationtesting.controller.AdapterDescription
import pl.rynasiewicz.mutationtesting.controller.RunContext
import pl.rynasiewicz.mutationtesting.controller.RunObserver
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.TargetsRejected
import java.nio.file.Path

/**
 * The wizard's last step: in a trusted project only, runs a generated workspace's `describe` and
 * target listing (each under its own timeout) and samples the naming-based related tests. It never
 * starts a mutation run. Trust is asked again right before each command, since it can be revoked
 * while the wizard is open.
 */
class WizardVerification(private val runner: CommandRunner, private val isTrusted: () -> Boolean) {
    sealed interface Result {
        data class Skipped(val reason: String) : Result
        data class Checked(val steps: List<Step>) : Result
    }

    data class Step(val name: String, val ok: Boolean, val message: String)

    fun verify(workspace: Workspace, workspaceRoot: Path): Result {
        val context = RunContext(workspaceRoot, emptyMap(), System::getenv)
        val steps = mutableListOf<Step>()
        if (!isTrusted()) return Result.Skipped(UNTRUSTED)
        val stderr = Collector()
        when (val outcome = runner.describe(workspace, context, stderr)) {
            null -> steps += Step(DESCRIBE, true, "the adapter declares no describe command")
            else -> steps += describeStep(workspace.adapter?.describe.orEmpty(), outcome, stderr.lines)
        }
        // listTargets runs the same adapter, so it would only repeat describe's failure.
        if (!steps.last().ok) {
            steps += Step(TARGETS, false, NOT_RUN)
            steps += Step(SAMPLE, false, NOT_RUN)
            return Result.Checked(steps)
        }
        if (workspace.adapter?.listTargets != null && !isTrusted()) return Result.Skipped(UNTRUSTED)
        val (targetStep, discovery) = targetsStep(workspace, workspaceRoot, context)
        steps += targetStep
        if (discovery != null) steps += sampleStep(workspace, workspaceRoot)
        return Result.Checked(steps)
    }

    private fun describeStep(argv: List<String>, outcome: CaptureOutcome, stderr: List<String>): Step {
        val command = argv.joinToString(" ")
        return when (outcome) {
            is CaptureOutcome.Printed -> try {
                val d = AdapterDescription.parse(outcome.output)
                val tool = d.toolName?.let { name -> " (" + listOfNotNull(name, d.toolVersion).joinToString(" ") + ")" }.orEmpty()
                Step(DESCRIBE, true, "${d.adapterId} ${d.adapterVersion}$tool")
            } catch (e: DescribeRejected) {
                Step(DESCRIBE, false, "$command printed output the protocol rejects (${e.errors.joinToString("; ")}):\n${raw(outcome.output)}")
            }
            is CaptureOutcome.Failed -> Step(DESCRIBE, false, exited(shown(outcome.argv, command), outcome.exitCode, stderr))
            is CaptureOutcome.TimedOut -> Step(DESCRIBE, false, "${shown(outcome.argv, command)} timed out")
            is CaptureOutcome.ConfigProblem -> Step(DESCRIBE, false, outcome.message)
        }
    }

    private fun targetsStep(workspace: Workspace, root: Path, context: RunContext): Pair<Step, Discovery?> {
        val discovery = if (workspace.adapter?.listTargets == null) {
            DefaultDiscovery.discover(workspace, root)
        } else {
            val stderr = Collector()
            val command = workspace.adapter.listTargets.joinToString(" ")
            when (val outcome = runner.listTargets(workspace, context, stderr)) {
                is CaptureOutcome.Printed -> try {
                    Discovery.fromListTargets(outcome.output)
                } catch (e: TargetsRejected) {
                    return Step(TARGETS, false, "${e.message}:\n${raw(outcome.output)}") to null
                }
                is CaptureOutcome.Failed -> return Step(TARGETS, false, exited(shown(outcome.argv, command), outcome.exitCode, stderr.lines)) to null
                is CaptureOutcome.TimedOut -> return Step(TARGETS, false, "${shown(outcome.argv, command)} timed out${workspace.timeouts?.listTargets?.let { " after $it s" }.orEmpty()} and was stopped") to null
                is CaptureOutcome.ConfigProblem -> return Step(TARGETS, false, outcome.message) to null
            }
        }
        val count = discovery.targets.size
        if (count == 0) {
            val globs = workspace.sources?.include.orEmpty().joinToString(", ").ifEmpty { "(no sources.include)" }
            return Step(TARGETS, false, "0 targets; check sources.include: $globs") to null
        }
        return Step(TARGETS, true, "$count targets") to discovery
    }

    /** Learned links and the adapter's own listing are left out on purpose: this is what naming alone pairs. */
    private fun sampleStep(workspace: Workspace, root: Path): Step {
        val naming = DefaultDiscovery.discover(workspace, root)
        val total = naming.targets.size
        val unpaired = naming.unmatchedTargets
        val paired = total - unpaired.size
        if (total > 0 && paired == 0) {
            val rule = workspace.tests?.preset?.let { "the '$it' naming preset" } ?: "tests.naming"
            return Step(SAMPLE, false, "0/$total source files matched by sources.include have a related test (naming only); check $rule")
        }
        val shown = unpaired.take(UNPAIRED_SHOWN)
        val more = if (unpaired.size > shown.size) "\n  ... ${unpaired.size - shown.size} more" else ""
        val list = if (shown.isEmpty()) "" else "; without one:\n" + shown.joinToString("\n") { "  $it" } + more
        return Step(SAMPLE, true, "$paired/$total source files matched by sources.include have a related test (naming only)$list")
    }

    /** The command, its exit code and the last [STDERR_SHOWN] stderr lines. */
    private fun exited(command: String, exitCode: Int, stderr: List<String>): String {
        val lines = stderr.filter { it.isNotBlank() }
        val tail = lines.takeLast(STDERR_SHOWN)
        val cut = if (lines.size > tail.size) "... ${lines.size - tail.size} earlier lines\n" else ""
        return "$command exited with $exitCode:\n" + if (tail.isEmpty()) "(no stderr)" else cut + tail.joinToString("\n")
    }

    /** The launched argv, falling back to the configured [command] when the runner did not report it. */
    private fun shown(argv: List<String>, command: String) = if (argv.isEmpty()) command else argv.joinToString(" ")

    private fun raw(output: String) = output.ifEmpty { "(empty)" }

    private class Collector : RunObserver {
        val lines = mutableListOf<String>()
        override fun event(event: AdapterEvent) = Unit
        override fun output(line: String) {
            lines += line
        }
        override fun warning(message: String) = Unit
    }

    companion object {
        const val DESCRIBE = "describe"
        const val TARGETS = "targets"
        const val SAMPLE = "related tests"
        private const val UNPAIRED_SHOWN = 10
        private const val STDERR_SHOWN = 20
        private const val NOT_RUN = "not run: describe failed"
        private const val UNTRUSTED = "Verification runs adapter commands; it runs only after you trust this project."
    }
}
