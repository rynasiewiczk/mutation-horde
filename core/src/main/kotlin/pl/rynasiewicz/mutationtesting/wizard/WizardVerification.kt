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
 * The wizard's last step: in a trusted project only, runs the descriptor's setup commands and the
 * adapter's `prepare` (each under [setupTimeoutSeconds]), then a generated workspace's `describe` and
 * target listing (each under its own timeout) and samples the naming-based related tests. It never
 * starts a mutation run. Trust is asked again right before each command, since it can be revoked
 * while the wizard is open.
 */
class WizardVerification(
    private val runner: CommandRunner,
    private val isTrusted: () -> Boolean,
    /** Setup and `prepare` may build and publish (Gradle, `dart pub get`), so this is generous. */
    private val setupTimeoutSeconds: Int = SETUP_TIMEOUT_SECONDS,
) {
    sealed interface Result {
        data class Skipped(val reason: String) : Result
        data class Checked(val steps: List<Step>) : Result
    }

    /** What a step found, typed so the summary never parses [Step.message]. */
    sealed interface StepOutcome {
        /** [detail] is the adapter's identity line for describe, empty elsewhere. */
        data class Ok(val detail: String = "") : StepOutcome
        data class Failed(val detail: String) : StepOutcome
        data class NotRun(val after: String) : StepOutcome
        data class Targets(val count: Int) : StepOutcome
        data class Pairing(val paired: Int, val total: Int, val unpaired: List<String>) : StepOutcome
    }

    /** [message] is the technical text for the details view; [outcome] is what the summary reads. */
    data class Step(val name: String, val outcome: StepOutcome, val message: String) {
        val ok: Boolean
            get() = when (outcome) {
                is StepOutcome.Ok -> true
                is StepOutcome.Failed, is StepOutcome.NotRun -> false
                is StepOutcome.Targets -> outcome.count > 0
                is StepOutcome.Pairing -> outcome.total == 0 || outcome.paired > 0
            }
    }

    /** [setup] holds argv already expanded for this OS, e.g. [AdapterDescriptor.verifySetup]. */
    fun verify(workspace: Workspace, workspaceRoot: Path, setup: List<List<String>> = emptyList()): Result {
        val context = RunContext(workspaceRoot, emptyMap(), System::getenv)
        val steps = mutableListOf<Step>()
        if (!isTrusted()) return Result.Skipped(UNTRUSTED)
        for ((i, argv) in setup.withIndex()) {
            if (i > 0 && !isTrusted()) return Result.Skipped(UNTRUSTED)
            val stderr = Collector()
            val step = commandStep(SETUP, argv, runner.command(SETUP, workspace, argv, setupTimeoutSeconds, context, stderr), stderr.lines)
            if (!step.ok) {
                val ran = setup.take(i).joinToString("; ") { it.joinToString(" ") }
                val reported = if (i == 0) step else step.copy(message = "${step.message}\nalready ran: $ran")
                return Result.Checked(stopped(steps + reported, SETUP, PREPARE, DESCRIBE, TARGETS, SAMPLE))
            }
        }
        if (setup.isNotEmpty()) steps += Step(SETUP, StepOutcome.Ok(), setup.joinToString("; ") { it.joinToString(" ") })
        if (workspace.adapter?.prepare != null) {
            if (setup.isNotEmpty() && !isTrusted()) return Result.Skipped(UNTRUSTED)
            val stderr = Collector()
            val outcome = runner.prepare(workspace, context, stderr, setupTimeoutSeconds)!!
            val step = commandStep(PREPARE, workspace.adapter.prepare, outcome, stderr.lines)
            steps += step
            if (!step.ok) return Result.Checked(stopped(steps, PREPARE, DESCRIBE, TARGETS, SAMPLE))
        }
        if (steps.isNotEmpty() && !isTrusted()) return Result.Skipped(UNTRUSTED)
        val stderr = Collector()
        when (val outcome = runner.describe(workspace, context, stderr)) {
            null -> steps += Step(DESCRIBE, StepOutcome.Ok(), "the adapter declares no describe command")
            else -> steps += describeStep(workspace.adapter?.describe.orEmpty(), outcome, stderr.lines)
        }
        // listTargets runs the same adapter, so it would only repeat describe's failure.
        if (!steps.last().ok) return Result.Checked(stopped(steps, DESCRIBE, TARGETS, SAMPLE))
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
                "${d.adapterId} ${d.adapterVersion}$tool".let { Step(DESCRIBE, StepOutcome.Ok(it), it) }
            } catch (e: DescribeRejected) {
                failed(DESCRIBE, "$command printed output the protocol rejects (${e.errors.joinToString("; ")}):\n${raw(outcome.output)}")
            }
            is CaptureOutcome.Failed -> failed(DESCRIBE, exited(shown(outcome.argv, command), outcome.exitCode, stderr))
            is CaptureOutcome.TimedOut -> failed(DESCRIBE, "${shown(outcome.argv, command)} timed out")
            is CaptureOutcome.ConfigProblem -> failed(DESCRIBE, outcome.message)
        }
    }

    /** A setup or prepare command: its stdout is noise, only its exit matters. */
    private fun commandStep(name: String, argv: List<String>, outcome: CaptureOutcome, stderr: List<String>): Step {
        val command = argv.joinToString(" ")
        return when (outcome) {
            is CaptureOutcome.Printed -> Step(name, StepOutcome.Ok(), command)
            is CaptureOutcome.Failed -> failed(name, exited(shown(outcome.argv, command), outcome.exitCode, stderr))
            is CaptureOutcome.TimedOut -> failed(name, "${shown(outcome.argv, command)} timed out after $setupTimeoutSeconds s and was stopped")
            is CaptureOutcome.ConfigProblem -> failed(name, outcome.message)
        }
    }

    /** [steps] ending in [failed]'s step, then every later step in [order] marked not run. */
    private fun stopped(steps: List<Step>, failed: String, vararg order: String): List<Step> =
        steps + order.toList().filter { it != failed }.map { Step(it, StepOutcome.NotRun(failed), "not run: $failed failed") }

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
                    return failed(TARGETS, "${e.message}:\n${raw(outcome.output)}") to null
                }
                is CaptureOutcome.Failed -> return failed(TARGETS, exited(shown(outcome.argv, command), outcome.exitCode, stderr.lines)) to null
                is CaptureOutcome.TimedOut -> return failed(TARGETS, "${shown(outcome.argv, command)} timed out${workspace.timeouts?.listTargets?.let { " after $it s" }.orEmpty()} and was stopped") to null
                is CaptureOutcome.ConfigProblem -> return failed(TARGETS, outcome.message) to null
            }
        }
        val count = discovery.targets.size
        if (count == 0) {
            val globs = workspace.sources?.include.orEmpty().joinToString(", ").ifEmpty { "(no sources.include)" }
            return Step(TARGETS, StepOutcome.Targets(0), "0 targets; check sources.include: $globs") to null
        }
        return Step(TARGETS, StepOutcome.Targets(count), "$count targets") to discovery
    }

    /** Learned links and the adapter's own listing are left out on purpose: this is what naming alone pairs. */
    private fun sampleStep(workspace: Workspace, root: Path): Step {
        val naming = DefaultDiscovery.discover(workspace, root)
        val total = naming.targets.size
        val unpaired = naming.unmatchedTargets
        val paired = total - unpaired.size
        if (total > 0 && paired == 0) {
            val rule = workspace.tests?.preset?.let { "the '$it' naming preset" } ?: "tests.naming"
            return Step(SAMPLE, StepOutcome.Pairing(paired, total, unpaired), "0/$total source files in scope have a related test (naming only); check $rule")
        }
        val shown = unpaired.take(UNPAIRED_SHOWN)
        val more = if (unpaired.size > shown.size) "\n  ... ${unpaired.size - shown.size} more" else ""
        val list = if (shown.isEmpty()) "" else "; without one:\n" + shown.joinToString("\n") { "  $it" } + more
        return Step(SAMPLE, StepOutcome.Pairing(paired, total, unpaired), "$paired/$total source files in scope have a related test (naming only)$list")
    }

    private fun failed(name: String, message: String) = Step(name, StepOutcome.Failed(message), message)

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
        const val SETUP = "setup"
        const val PREPARE = "prepare"
        const val DESCRIBE = "describe"
        const val TARGETS = "targets"
        const val SAMPLE = "related tests"
        private const val UNPAIRED_SHOWN = 10
        private const val STDERR_SHOWN = 20
        const val SETUP_TIMEOUT_SECONDS = 600
        private const val UNTRUSTED = "Verification runs adapter commands; it runs only after you trust this project."
    }
}
