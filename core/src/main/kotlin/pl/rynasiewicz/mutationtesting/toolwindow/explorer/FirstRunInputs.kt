package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.ConfigVersionGuard
import pl.rynasiewicz.mutationtesting.config.LocatedError
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.FirstRunState.Config
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.FirstRunState.Targets

/** Turns what the Explorer loaded into the inputs of [FirstRunState.of]. */
object FirstRunInputs {
    /** [versionRefusal] is the version guard's message for the committed file, if it refused one. */
    fun config(errors: List<LocatedError>, versionRefusal: String?): Config = when {
        errors.isEmpty() -> Config.Ok
        errors.first().message.startsWith(ConfigLoader.NO_CONFIG) -> Config.Absent
        versionRefusal != null && NEWER in versionRefusal -> Config.Newer
        else -> Config.Errors(errors.size)
    }

    /** The guard's refusal for [file], or null when it may be read. */
    fun versionRefusal(file: java.nio.file.Path): String? = (ConfigVersionGuard.check(file) as? ConfigVersionGuard.Decision.Refused)?.message

    /** [problems] are the discovery problems of every workspace; [listed] is false until a listing was attempted. */
    fun targets(problems: List<String>, anyTarget: Boolean, workspace: String?, listed: Boolean): Targets = when {
        !listed -> Targets.NotListed
        problems.any { START_FAILURE in it } -> Targets.ExecutableNotFound(executable(problems.first { START_FAILURE in it }))
        problems.isNotEmpty() -> Targets.ListTargetsFailed
        !anyTarget -> Targets.Zero(workspace.orEmpty())
        else -> Targets.Found
    }

    /** The program named by "listTargets: could not start <argv>: <cause>". */
    fun executable(problem: String): String =
        problem.substringAfter(START_FAILURE).trim().substringBefore(' ').substringBefore(':')

    private const val NEWER = "newer than"
    private const val START_FAILURE = "could not start"
}
