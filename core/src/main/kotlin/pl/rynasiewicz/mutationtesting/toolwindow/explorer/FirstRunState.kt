package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.run.ExecutionPolicy

/**
 * What the Explorer shows before there is anything to list, as a plain function of the project's trust, its config and the
 * last target listing. Sentence-case copy; every state names the links it offers.
 */
enum class FirstRunState {
    UNTRUSTED, UNTRUSTED_NO_CONFIG, NO_CONFIG, CONFIG_ERRORS, NEWER_CONFIG, EXECUTABLE_NOT_FOUND, LIST_TARGETS_FAILED, NO_TARGETS, READY_NO_RUNS, READY;

    sealed interface Config {
        data object Absent : Config
        data class Errors(val count: Int) : Config

        /** A config version or protocol this plugin cannot read: not counted as an error. */
        data object Newer : Config
        data object Ok : Config
    }

    sealed interface Targets {
        data object NotListed : Targets
        data class ExecutableNotFound(val executable: String) : Targets
        data object ListTargetsFailed : Targets
        data class Zero(val workspace: String) : Targets
        data object Found : Targets
    }

    enum class Link(val text: String) {
        TRUST("Trust Project..."),
        LEARN_MORE("Learn more"),
        SET_UP("Set Up Mutation Testing..."),
        OPEN_CONFIG("Open Config"),
        RERUN_WIZARD("Re-run Setup Wizard..."),
        CHECK_UPDATES("Check for Updates..."),
        SHOW_OUTPUT("Show Output"),
        CHECK_SETUP("Check Setup"),
        RUN("Run Mutation Testing"),
    }

    /** The tree's text and links for a state. */
    data class View(val text: String, val links: List<Link>)

    companion object {
        fun of(trusted: Boolean, config: Config, targets: Targets, hasRuns: Boolean): FirstRunState = when {
            !trusted && config is Config.Absent -> UNTRUSTED_NO_CONFIG
            !trusted -> UNTRUSTED
            config is Config.Absent -> NO_CONFIG
            config is Config.Errors -> CONFIG_ERRORS
            config is Config.Newer -> NEWER_CONFIG
            targets is Targets.ExecutableNotFound -> EXECUTABLE_NOT_FOUND
            targets is Targets.ListTargetsFailed -> LIST_TARGETS_FAILED
            targets is Targets.Zero -> NO_TARGETS
            !hasRuns -> READY_NO_RUNS
            else -> READY
        }

        /** The text for [state]; [config] and [targets] supply the counts and names it mentions. Null for [READY], which has a tree. */
        fun view(state: FirstRunState, config: Config = Config.Ok, targets: Targets = Targets.Found): View? = when (state) {
            UNTRUSTED -> View(ExecutionPolicy.EXPLORER_HEADLINE, listOf(Link.TRUST, Link.LEARN_MORE, Link.CHECK_SETUP))
            UNTRUSTED_NO_CONFIG -> View("No mutation testing configuration, and this project is not trusted yet", listOf(Link.SET_UP, Link.LEARN_MORE))
            NO_CONFIG -> View("No mutation testing configuration", listOf(Link.SET_UP, Link.LEARN_MORE))
            CONFIG_ERRORS -> View(configErrors((config as? Config.Errors)?.count ?: 1), listOf(Link.OPEN_CONFIG, Link.RERUN_WIZARD))
            NEWER_CONFIG -> View("This config needs a newer plugin version", listOf(Link.CHECK_UPDATES, Link.OPEN_CONFIG))
            EXECUTABLE_NOT_FOUND -> View("Can't start `${(targets as? Targets.ExecutableNotFound)?.executable.orEmpty()}`: not found", listOf(Link.OPEN_CONFIG, Link.SHOW_OUTPUT, Link.CHECK_SETUP))
            LIST_TARGETS_FAILED -> View("Listing targets failed", listOf(Link.OPEN_CONFIG, Link.SHOW_OUTPUT, Link.CHECK_SETUP))
            NO_TARGETS -> View("No targets found in ${(targets as? Targets.Zero)?.workspace.orEmpty()}", listOf(Link.OPEN_CONFIG, Link.SHOW_OUTPUT, Link.CHECK_SETUP))
            READY_NO_RUNS -> View("No runs yet", listOf(Link.RUN))
            READY -> null
        }

        private fun configErrors(count: Int) = if (count == 1) "The config has 1 error" else "The config has $count errors"
    }
}
