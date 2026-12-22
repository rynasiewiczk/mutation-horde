package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.ConfigTarget
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.ConfigVersionGuard
import pl.rynasiewicz.mutationtesting.config.FileLocation
import pl.rynasiewicz.mutationtesting.config.LocatedError
import pl.rynasiewicz.mutationtesting.controller.StartFailure
import pl.rynasiewicz.mutationtesting.release.DocsLinks
import pl.rynasiewicz.mutationtesting.run.ExecutionPolicy
import java.nio.file.Path

/**
 * The Explorer's first-run state: what it shows before there is anything to list, as a plain function of what the Explorer
 * loaded (config errors and version refusal, trust, the last target listing, whether a run exists). The result carries the
 * state, its sentence-case text and the links with what each one does; the panel only renders it and performs a link's
 * [Target]. Trust refusal wording comes from [ExecutionPolicy].
 */
object FirstRunView {
    enum class State {
        UNTRUSTED, UNTRUSTED_NO_CONFIG, NO_CONFIG, CONFIG_ERRORS, NEWER_CONFIG, EXECUTABLE_NOT_FOUND, LIST_TARGETS_FAILED, NO_TARGETS, READY_NO_RUNS, READY
    }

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

    /** What following a link does; the panel maps each to the IDE call that performs it. */
    sealed interface Target {
        data object Trust : Target
        data class Browse(val url: String) : Target
        data class OpenConfig(val location: FileLocation) : Target

        /** The setup wizard; whether a committed config is already there to rewrite is checked when the link is followed. */
        data object Wizard : Target
        data object CheckUpdates : Target
        data object ShowRunOutput : Target
        data object CheckSetup : Target
        data object Run : Target
    }

    data class Link(val text: String, val target: Target)

    /** The tree's empty text and links for a state. */
    data class View(val state: State, val text: String, val links: List<Link>)

    /** The discovery of every workspace, as far as the first-run state needs it. */
    data class Listing(val problems: List<String>, val startFailure: StartFailure?, val anyTarget: Boolean, val workspace: String?)

    /**
     * One load's facts, published together so a render never mixes two loads, trust included. [listing] is null until a listing
     * was attempted. [versionRefusal] is the version guard's message for the committed file and matters only when there are [errors].
     */
    data class Loaded(val trusted: Boolean, val errors: List<LocatedError>, val versionRefusal: String?, val listing: Listing?, val hasRuns: Boolean) {
        companion object {
            /** Before the first load: nothing is claimed beyond "no config problem". */
            val NONE = Loaded(trusted = true, emptyList(), null, null, false)
        }
    }

    /** [rootsEmpty] and [searching] say whether the tree has rows and whether a search filter is typed. */
    class Inputs(val projectRoot: Path, val loaded: Loaded, val rootsEmpty: Boolean, val searching: Boolean)

    /** The README of the release this build is (release spec 20). */
    val LEARN_MORE_URL: String get() = DocsLinks.resolve(DocsLinks.README)

    /** Whether targets are listed at all: never without a config, never before trust. */
    fun listsTargets(trusted: Boolean, hasConfig: Boolean): Boolean = hasConfig && trusted

    /** The version guard's refusal for [file], or null when it may be read. */
    fun versionRefusal(file: Path): String? = (ConfigVersionGuard.check(file) as? ConfigVersionGuard.Decision.Refused)?.message

    /** The first-run view to show, or null when the tree (or a search with no hits) is shown instead. */
    fun of(inputs: Inputs): View? {
        val loaded = inputs.loaded
        val config = config(loaded.errors, loaded.versionRefusal)
        val targets = targets(loaded.listing)
        val state = state(loaded.trusted, config, targets, loaded.hasRuns)
        val showsText = !inputs.searching && (state != State.READY_NO_RUNS || inputs.rootsEmpty)
        return if (showsText) view(state, config, targets, inputs.projectRoot, loaded.errors) else null
    }

    fun config(errors: List<LocatedError>, versionRefusal: String?): Config = when {
        errors.isEmpty() -> Config.Ok
        errors.first().message.startsWith(ConfigLoader.NO_CONFIG) -> Config.Absent
        versionRefusal?.contains(NEWER) == true -> Config.Newer
        else -> Config.Errors(errors.size)
    }

    fun targets(listing: Listing?): Targets = when {
        listing == null -> Targets.NotListed
        listing.startFailure != null -> Targets.ExecutableNotFound(listing.startFailure.program)
        listing.problems.isNotEmpty() -> Targets.ListTargetsFailed
        !listing.anyTarget -> Targets.Zero(listing.workspace.orEmpty())
        else -> Targets.Found
    }

    fun state(trusted: Boolean, config: Config, targets: Targets, hasRuns: Boolean): State = when {
        !trusted && config is Config.Absent -> State.UNTRUSTED_NO_CONFIG
        !trusted -> State.UNTRUSTED
        config is Config.Absent -> State.NO_CONFIG
        config is Config.Errors -> State.CONFIG_ERRORS
        config is Config.Newer -> State.NEWER_CONFIG
        targets is Targets.ExecutableNotFound -> State.EXECUTABLE_NOT_FOUND
        targets is Targets.ListTargetsFailed -> State.LIST_TARGETS_FAILED
        targets is Targets.Zero -> State.NO_TARGETS
        !hasRuns -> State.READY_NO_RUNS
        else -> State.READY
    }

    /** The text and links for [state]; null for [State.READY], which has a tree. */
    fun view(state: State, config: Config, targets: Targets, projectRoot: Path, errors: List<LocatedError>): View? {
        val trust = Link("Trust Project...", Target.Trust)
        val learnMore = Link("Learn more", Target.Browse(LEARN_MORE_URL))
        val setUp = Link("Set Up Mutation Testing...", Target.Wizard)
        val openConfig = Link("Open Config", Target.OpenConfig(ConfigTarget.of(projectRoot, errors)))
        val rerunWizard = Link("Re-run Setup Wizard...", Target.Wizard)
        val checkUpdates = Link("Check for Updates...", Target.CheckUpdates)
        val showOutput = Link("Show Output", Target.ShowRunOutput)
        val checkSetup = Link("Check Setup", Target.CheckSetup)
        val run = Link("Run Mutation Testing", Target.Run)
        val text: String
        val links: List<Link>
        when (state) {
            State.UNTRUSTED -> { text = ExecutionPolicy.EXPLORER_HEADLINE; links = listOf(trust, learnMore, checkSetup) }
            State.UNTRUSTED_NO_CONFIG -> { text = "No mutation testing configuration, and this project is not trusted yet"; links = listOf(setUp, learnMore) }
            State.NO_CONFIG -> { text = "No mutation testing configuration"; links = listOf(setUp, learnMore) }
            State.CONFIG_ERRORS -> { text = errorSummary((config as? Config.Errors)?.count ?: 1); links = listOf(openConfig, rerunWizard) }
            State.NEWER_CONFIG -> { text = "This config needs a newer plugin version"; links = listOf(checkUpdates, openConfig) }
            State.EXECUTABLE_NOT_FOUND -> {
                text = "Can't start `${(targets as? Targets.ExecutableNotFound)?.executable.orEmpty()}`: not found"
                links = listOf(openConfig, showOutput, checkSetup)
            }
            State.LIST_TARGETS_FAILED -> { text = "Listing targets failed"; links = listOf(openConfig, showOutput, checkSetup) }
            State.NO_TARGETS -> { text = (targets as? Targets.Zero)?.workspace?.takeIf { it.isNotEmpty() }?.let { "No targets found in $it" } ?: "No targets found"; links = listOf(openConfig, showOutput, checkSetup) }
            State.READY_NO_RUNS -> { text = "No runs yet"; links = listOf(run) }
            State.READY -> return null
        }
        return View(state, text, links)
    }

    /**
     * Splits [text] into lines of at most [maxChars], breaking after a space or path separator when one falls in the line,
     * else hard at [maxChars]: the tree's empty text never wraps by itself.
     */
    fun wrap(text: String, maxChars: Int): List<String> {
        require(maxChars > 0)
        val lines = mutableListOf<String>()
        var rest = text.trim()
        while (rest.length > maxChars) {
            val cut = rest.substring(0, maxChars).lastIndexOfAny(charArrayOf(' ', '\\', '/'))
                .let { if (it <= 0) maxChars else it + 1 }
            lines += rest.substring(0, cut).trimEnd()
            rest = rest.substring(cut).trimStart()
        }
        if (rest.isNotEmpty()) lines += rest
        return lines
    }

    /** The one wording of the config error count, shared by the Explorer and the settings page. */
    fun errorSummary(count: Int): String = "The config has $count error${if (count == 1) "" else "s"}"

    private const val NEWER = "newer than"
}
