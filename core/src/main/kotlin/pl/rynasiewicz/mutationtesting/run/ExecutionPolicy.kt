package pl.rynasiewicz.mutationtesting.run

/**
 * What may run, and the one sentence to show when it may not (ADR 0001, ADR 0002). A checked-out repo can
 * supply commands, so before the project is trusted only a program the repo did not supply runs, and only
 * a bundled probe. Pure: it loads no config and knows no IDE type; callers pass what they know.
 *
 * Note: a bare argv[0] (no separator) is looked up on `PATH`, but Windows may also resolve it against the
 * working directory, which is inside the repo. A bare name is therefore not proof the repo did not supply it.
 */
object ExecutionPolicy {
    /** Why something is refused; each has one [refusal] sentence on every surface. */
    enum class Reason(val sentence: String) {
        RUN("Mutation runs start commands from the project's config, so they stay off until you trust this project."),
        DISCOVERY("Listing targets and discovering tests runs commands from the project's config, so it stays off until you trust this project."),
        SETUP_COMMAND("Setup checks and verification run the adapter's commands, so they stay off until you trust this project."),
        READ_TESTS("Copying a run prompt reads the project's tests, so it stays off until you trust this project."),
    }

    /** Where an argv comes from: the project's config, or a probe bundled with the plugin. */
    enum class ArgvSource { CONFIG, BUNDLED_PROBE }

    /** The sentence for [reason]. */
    fun refusal(reason: Reason): String = reason.sentence

    /** The Explorer headline when more than one reason applies. */
    const val EXPLORER_HEADLINE = "Mutation runs and test discovery stay off until you trust this project"

    /**
     * Null when the project may launch adapter commands, else the sentence to show. [configErrors] is asked only
     * once the project is trusted, so an untrusted project never has its config read for this decision. The config-error
     * text is not a [Reason]: it reports a fault, not a trust refusal.
     */
    fun launchRefusal(trusted: Boolean, configErrors: () -> List<String>): String? {
        if (!trusted) return refusal(Reason.RUN)
        val errors = configErrors()
        return if (errors.isEmpty()) null else "The mutation config has errors: " + errors.joinToString("; ")
    }

    /** Whether [argv] of [source] may start now. */
    fun mayRun(argv: List<String>, source: ArgvSource, trusted: Boolean): Boolean {
        if (argv.isEmpty() || hasEnvReference(argv.first())) return false
        if (trusted) return true
        return source == ArgvSource.BUNDLED_PROBE && !isRepoRelative(argv.first())
    }

    private val REPO_RELATIVE = Regex("""\$\{(workspaceRoot|adapterDir|projectRoot|configDir)}|^\.{1,2}[/\\]""")

    /** A program found through the checked-out repo. An escaped `$${...}` counts too: refusing is the safe side. */
    fun isRepoRelative(argv0: String): Boolean = REPO_RELATIVE.containsMatchIn(argv0)

    /** `${env:...}` in argv[0] would let the environment choose the program; an escaped `$${env:` is literal text. */
    fun hasEnvReference(argv0: String): Boolean = argv0.replace("\$\${", "").contains("\${env:")

    /** The adapter keys that hold a command array. */
    val COMMAND_KEYS = listOf("prepare", "listTargets", "describe", "listImports", "run", "cleanup")

    /** The keys the local layer may not set inside an OS override: commands, the executable and the environment. */
    val LOCAL_OS_FORBIDDEN_KEYS = COMMAND_KEYS + listOf("executable", "env")

    /** Whether [name] is one of [reserved]; Windows environment names ignore letter case. */
    fun isReservedEnv(name: String, reserved: Set<String>): Boolean = reserved.any { it.equals(name, ignoreCase = true) }
}
