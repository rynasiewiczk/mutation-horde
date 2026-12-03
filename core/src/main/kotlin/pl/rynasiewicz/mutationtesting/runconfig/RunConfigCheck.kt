package pl.rynasiewicz.mutationtesting.runconfig

import pl.rynasiewicz.mutationtesting.config.ArgvRules
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.LoadResult
import pl.rynasiewicz.mutationtesting.config.VariableException
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.console.RerunPlan
import pl.rynasiewicz.mutationtesting.controller.CaptureOutcome
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.TargetsRejected
import pl.rynasiewicz.mutationtesting.protocol.ProtocolSchema
import java.nio.file.Files
import java.nio.file.Path

/** Which run-configuration controls a workspace's adapter capabilities allow. */
data class Gates(val timeout: Boolean, val sample: Boolean, val nested: Boolean, val tests: Boolean, val jobs: Boolean, val inPlaceNotice: Boolean) {
    companion object {
        fun of(workspace: Workspace): Gates {
            val declared = workspace.adapter?.capabilities.orEmpty()
            return Gates(
                timeout = Capability.MUTANT_TIMEOUT in declared,
                sample = Capability.SAMPLE in declared,
                nested = Capability.NESTED in declared,
                tests = Capability.TEST_SELECTION in declared,
                jobs = Capability.PARALLEL_JOBS in declared,
                inPlaceNotice = workspace.adapter?.mutatesInPlace == true,
            )
        }
    }
}

/** Validates a run configuration against the merged config; no command is started. */
class RunConfigCheck(private val isTrusted: () -> Boolean, private val isRunning: (String) -> Boolean) {
    fun check(settings: RunSettings, projectRoot: Path): List<String> {
        if (!isTrusted()) return listOf(UNTRUSTED)
        val base = ConfigLoader.load(projectRoot, emptyList())
        if (base.errors.isNotEmpty()) return errors(base)
        if (settings.legacyRerun) return listOf("This run configuration is a re-run saved by an older version; run Re-run this mutant again from the Explorer")
        val name = settings.workspace ?: return listOf("Choose a workspace")
        if (name !in workspaceNames(base)) return listOf("Workspace '$name' is not in the config")
        val load = ConfigLoader.load(projectRoot, listOfNotNull(settings.layer()))
        if (load.errors.isNotEmpty()) return errors(load)
        val config = load.config!!
        val workspace = config.workspaces.orEmpty().first { it.name == name }
        val declared = workspace.adapter?.capabilities.orEmpty()
        val problems = mutableListOf<String>()
        fun needs(set: Boolean, capability: Capability, gate: Boolean, what: String) {
            if (set && !gate) problems += "$what is set, but the adapter does not declare ${capability.wireName}"
        }
        val gates = Gates.of(workspace)
        needs(workspace.defaults?.timeout != null, Capability.MUTANT_TIMEOUT, gates.timeout, "A per-mutant timeout")
        needs(workspace.defaults?.sample != null, Capability.SAMPLE, gates.sample, "A sample size")
        needs(settings.nested != null, Capability.NESTED, gates.nested, "The nested option")
        needs(settings.tests != null, Capability.TEST_SELECTION, gates.tests, "Selected tests")
        // The merged defaults hold the run configuration's value too, so one check covers every layer.
        if (workspace.defaults?.jobs != null && !gates.jobs) problems += JOBS_IGNORED
        problems += ArgvRules.problems(workspace.adapter!!)
        try {
            val request = RunRequest.of(settings, config, projectRoot, env = System::getenv)
            // A Rerun Failed target is a comma-separated file list, so each part is checked.
            val files = request.target?.split(RerunPlan.SEPARATOR).orEmpty()
                .filter { runCatching { Files.isRegularFile(request.workspaceRoot.resolve(it)) }.getOrDefault(false) }
            if (Capability.FILE_TARGET !in declared) {
                files.forEach { problems += "The target $it is a file, but the adapter does not declare ${Capability.FILE_TARGET.wireName}" }
            }
        } catch (e: VariableException) {
            problems += e.message!!
        }
        if (gates.inPlaceNotice && isRunning(name)) problems += "Workspace '$name' mutates files in place and is already running"
        return problems
    }

    private fun errors(load: LoadResult): List<String> {
        // A layer that fails validation is never merged, so the version is read from the file the error points at.
        val pointer = "/$PROTOCOL_VERSION"
        val version = load.errors.firstOrNull { it.pointer == pointer }?.location?.file
            ?.let { runCatching { ConfigJson.read(Files.readString(it)).get(PROTOCOL_VERSION)?.asInt() }.getOrNull() }
        val supported = ProtocolSchema.protocolVersion
        val mismatch = version != null && version !in 1..supported
        return listOfNotNull(
            "The config speaks protocolVersion $version; this controller supports 1 to $supported".takeIf { mismatch },
        ) + load.errors.filterNot { mismatch && it.pointer == pointer }.map { "${it.pointer}: ${it.message}" }
    }

    companion object {
        private const val PROTOCOL_VERSION = "protocolVersion"
        private const val JOBS_IGNORED = "jobs is set, but the adapter does not declare parallel jobs"
        private const val UNTRUSTED = "Mutation runs start commands from the project's config, so they stay off until you trust this project."

        fun workspaceNames(load: LoadResult): List<String> =
            load.merged?.path("workspaces")?.mapNotNull { it.path("name").textValue() }.orEmpty()
    }
}

/**
 * What the target field offers, and why the list is empty when it failed; a typed target is always accepted.
 * [error] is one sentence for the editor; [details] holds the exit code, command or raw output for its details fold.
 */
data class TargetChoices(val targets: List<String>, val error: String?, val details: String? = null) {
    companion object {
        private const val NL = "\n"
        private const val NEXT_STEP = " Type a target by hand, or fix the adapter's listTargets command."

        fun of(
            workspace: Workspace,
            isTrusted: () -> Boolean,
            listTargets: () -> CaptureOutcome,
            discover: () -> Discovery,
        ): TargetChoices {
            if (workspace.adapter?.listTargets == null) return TargetChoices(discover().targets.map { it.path }, null)
            if (!isTrusted()) return TargetChoices(emptyList(), "Targets are not listed until you trust this project.")
            return when (val outcome = listTargets()) {
                is CaptureOutcome.Printed -> try {
                    TargetChoices(Discovery.fromListTargets(outcome.output).targets.map { it.path }, null)
                } catch (e: TargetsRejected) {
                    failed("The adapter listed targets in a form the plugin cannot read.", e.errors.joinToString(NL) + NL + NL + "Output:" + NL + outcome.output)
                }
                is CaptureOutcome.Failed -> failed("Listing targets failed.", "Exit code ${outcome.exitCode}" + NL + "Command: ${outcome.argv.joinToString(" ")}")
                is CaptureOutcome.TimedOut -> failed("Listing targets took too long and was stopped.", "Command: ${outcome.argv.joinToString(" ")}")
                is CaptureOutcome.ConfigProblem -> failed("The listTargets command could not be built from the config.", outcome.message)
            }
        }

        private fun failed(sentence: String, details: String) = TargetChoices(emptyList(), sentence + NEXT_STEP, details)
    }
}
