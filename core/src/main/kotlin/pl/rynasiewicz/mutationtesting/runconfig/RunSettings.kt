package pl.rynasiewicz.mutationtesting.runconfig

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import pl.rynasiewicz.mutationtesting.MutationTerms
import pl.rynasiewicz.mutationtesting.config.ConfigLabels
import pl.rynasiewicz.mutationtesting.config.ConfigLayer
import pl.rynasiewicz.mutationtesting.config.LayerSource
import pl.rynasiewicz.mutationtesting.config.LoadResult
import pl.rynasiewicz.mutationtesting.config.MutationConfig
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.config.Variables
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.discovery.TestSelection
import java.nio.file.Path

/**
 * What a "Mutation Test" run configuration stores: a workspace name and only the overrides it sets.
 * An absent field stays absent, so the config files' value shows through.
 */
data class RunSettings(
    val workspace: String? = null,
    val target: String? = null,
    val tests: String? = null,
    val sample: Int? = null,
    val nested: Boolean? = null,
    val timeout: Int? = null,
    val jobs: Int? = null,
    /** Comma-separated mutant ids for `${mutants}`; set only by Rerun Failed. */
    val mutants: String? = null,
    /** A rerun of part of an earlier run: labelled a subset and never the last score. */
    val subset: Boolean? = null,
    /** Whether [tests] is a selection; unset, a run with tests set counts as restricted. */
    val testsRestricted: Boolean? = null,
    /** An audit run: ignores are tested, and the run never becomes the shown score. */
    val audit: Boolean? = null,
    /** A diff run: the base ref whose merge-base with HEAD bounds the changed lines to mutate. */
    val since: String? = null,
    /**
     * Set only by Re-run this mutant: the text the mutant named by [mutants] must still hold. With it the run
     * is a single-mutant run and the adapter reads it, with [rerunFlaky], from the `MUTATION_RERUN` file.
     */
    val rerunOriginal: String? = null,
    /** The test ids the earlier run found flaky, which a single-mutant run's baseline tolerates. */
    val rerunFlaky: List<String>? = null,
    /** Read from a run configuration saved before the re-run text moved out of `extraArgv`; such a run is refused. */
    val legacyRerun: Boolean = false,
) {
    fun toMap(): Map<String, String> = listOfNotNull(
        workspace?.let { WORKSPACE to it },
        target?.let { TARGET to it },
        tests?.let { TESTS to it },
        sample?.let { SAMPLE to it.toString() },
        nested?.let { NESTED to it.toString() },
        timeout?.let { TIMEOUT to it.toString() },
        jobs?.let { JOBS to it.toString() },
        mutants?.let { MUTANTS to it },
        subset?.let { SUBSET to it.toString() },
        testsRestricted?.let { TESTS_RESTRICTED to it.toString() },
        audit?.let { AUDIT to it.toString() },
        since?.let { SINCE to it },
        rerunOriginal?.let { RERUN_ORIGINAL to it },
        rerunFlaky?.let { RERUN_FLAKY to it.joinToString(LIST_SEPARATOR) },
    ).toMap()

    /** The run-configuration merge layer, the last one; null without a workspace. */
    fun layer(): ConfigLayer? {
        val name = workspace ?: return null
        val factory = JsonNodeFactory.instance
        val defaults = factory.objectNode()
        sample?.let { defaults.put(SAMPLE, it) }
        nested?.let { defaults.put(NESTED, it) }
        timeout?.let { defaults.put(TIMEOUT, it) }
        jobs?.let { defaults.put(JOBS, it) }
        val entry = factory.objectNode().put(NAME, name)
        if (!defaults.isEmpty) entry.set<JsonNode>(DEFAULTS, defaults)
        val tree = factory.objectNode().also { it.putArray(WORKSPACES).add(entry) }
        return ConfigLayer(LayerSource.RUN_CONFIGURATION, null, tree)
    }

    companion object {
        const val WORKSPACE = "workspace"
        const val TARGET = "target"
        const val TESTS = "tests"
        const val SAMPLE = "sample"
        const val NESTED = "nested"
        const val TIMEOUT = "timeout"
        const val JOBS = "jobs"
        const val MUTANTS = "mutants"
        const val SUBSET = "subset"
        const val TESTS_RESTRICTED = "testsRestricted"
        const val AUDIT = "audit"
        const val SINCE = "since"
        const val RERUN_ORIGINAL = "rerunOriginal"
        const val RERUN_FLAKY = "rerunFlaky"
        /** Unit separator: never part of a test id. */
        const val LIST_SEPARATOR = ""
        private const val NAME = "name"
        private const val DEFAULTS = "defaults"
        private const val WORKSPACES = "workspaces"

        fun fromMap(map: Map<String, String>) = RunSettings(
            workspace = map[WORKSPACE],
            target = map[TARGET],
            tests = map[TESTS],
            sample = map[SAMPLE]?.toIntOrNull(),
            nested = map[NESTED]?.toBooleanStrictOrNull(),
            timeout = map[TIMEOUT]?.toIntOrNull(),
            jobs = map[JOBS]?.toIntOrNull(),
            mutants = map[MUTANTS],
            subset = map[SUBSET]?.toBooleanStrictOrNull(),
            testsRestricted = map[TESTS_RESTRICTED]?.toBooleanStrictOrNull(),
            audit = map[AUDIT]?.toBooleanStrictOrNull(),
            since = map[SINCE],
            rerunOriginal = map[RERUN_ORIGINAL],
            rerunFlaky = map[RERUN_FLAKY]?.split(LIST_SEPARATOR)?.filter { it.isNotEmpty() },
            legacyRerun = "extraArgv" in map && RERUN_ORIGINAL !in map,
        )
    }
}

/** A run configuration resolved against the merged config: the workspace, its root and the run-time variables. */
data class RunRequest(
    val workspace: Workspace,
    val workspaceRoot: Path,
    val target: String?,
    val tests: String?,
    /** Set when the run is sampled, so it is labelled sampled wherever its score shows. */
    val sampleSize: Int?,
    val variables: Map<String, String>,
    val subset: Boolean = false,
    /** `${tests}` is a selection rather than the full test set, so the run may not remove learned links. */
    val testsRestricted: Boolean = false,
    /** Each `${tests}` entry with the sources that related it; a test the run configuration names has [FROM_SETTINGS]. */
    val testProvenance: Map<String, List<String>> = emptyMap(),
    /**
     * The user narrowed `${tests}` (unticked tests, or named them in the run configuration). Discovery's
     * related-test selection is how a run is normally made, so it alone leaves this false.
     */
    val narrowed: Boolean = false,
    /** Ask the adapter for an audit run; see [RunSettings.audit]. */
    val audit: Boolean = false,
    /** The base ref of a diff run; see [RunSettings.since]. */
    val since: String? = null,
    /** The one mutant of a single-mutant run; see [RunSettings.rerunOriginal]. */
    val rerun: pl.rynasiewicz.mutationtesting.controller.RerunTarget? = null,
) {
    companion object {
        const val FROM_SETTINGS = "runConfiguration"
        /**
         * Expands `${…}` in the target and tests by the argv rules; throws on an unknown variable.
         * Without tests in [settings], `${tests}` is [select]'s choice for each comma-separated target;
         * throws when that choice is empty, so a target without related tests never starts.
         */
        fun of(
            settings: RunSettings,
            config: MutationConfig,
            projectRoot: Path,
            select: ((String) -> TestSelection)? = null,
            env: (String) -> String?,
        ): RunRequest {
            val workspace = config.workspaces.orEmpty().first { it.name == settings.workspace }
            val root = workspaceRoot(projectRoot, workspace)
            val variables = Variables(
                mapOf(
                    "projectRoot" to projectRoot.toAbsolutePath().toString(),
                    "workspaceRoot" to root.toString(),
                    "os" to Os.current().variableValue,
                ),
                env,
            )
            val target = settings.target?.let(variables::expand)
            val selections = if (settings.tests == null && select != null) target.orEmpty().split(TARGET_SEPARATOR).map(select) else null
            val tests = settings.tests?.let(variables::expand)
                ?: selections?.flatMap { it.tests }?.distinct()?.sorted()?.joinToString(TESTS_SEPARATOR)
            require(selections == null || !tests.isNullOrEmpty()) { "No related tests for ${target ?: workspace.name}: nothing to run" }
            val restricted = settings.testsRestricted ?: (settings.tests != null || selections?.all { it.restricted } == true)
            val defaults = workspace.defaults
            // A subset run (Rerun Failed) or an audit run never samples, whatever the config's default says.
            val declaresSample = pl.rynasiewicz.mutationtesting.config.Capability.SAMPLE in workspace.adapter?.capabilities.orEmpty()
            val sample = defaults?.sample?.takeIf { declaresSample }?.takeUnless { settings.subset == true || settings.audit == true }
            val values = listOfNotNull(
                target?.let { RunSettings.TARGET to it },
                tests?.let { RunSettings.TESTS to it },
                sample?.let { RunSettings.SAMPLE to it.toString() },
                defaults?.jobs?.let { RunSettings.JOBS to it.toString() },
                defaults?.timeout?.let { RunSettings.TIMEOUT to it.toString() },
                settings.mutants?.let { RunSettings.MUTANTS to it },
            ).toMap()
            val provenance = if (settings.tests != null) {
                tests.orEmpty().split(TESTS_SEPARATOR).filter { it.isNotEmpty() }.associateWith { listOf(FROM_SETTINGS) }
            } else {
                selections.orEmpty().flatMap { it.provenance.entries }.groupBy({ it.key }, { it.value }).mapValues { (_, lists) -> lists.flatten().distinct() }
            }
            val narrowed = settings.testsRestricted ?: (settings.tests != null)
            return RunRequest(workspace, root, target, tests, sample, values, settings.subset == true, restricted, provenance, narrowed, settings.audit == true, settings.since, rerunTarget(settings))
        }

        private fun rerunTarget(settings: RunSettings) = settings.rerunOriginal?.let { original ->
            settings.mutants?.let { id -> pl.rynasiewicz.mutationtesting.controller.RerunTarget(id, original, settings.rerunFlaky.orEmpty()) }
        }

        private const val TARGET_SEPARATOR = ","
        const val TESTS_SEPARATOR = ";"

        fun workspaceRoot(projectRoot: Path, workspace: Workspace): Path =
            projectRoot.resolve(workspace.root.orEmpty()).toAbsolutePath().normalize()
    }
}

/**
 * The run-configuration editor's view of the config: loaded once per [reload], so switching the
 * workspace combo never re-reads the files. [reload] does file I/O; call it off the EDT.
 */
class EditorConfigCache(private val loader: () -> LoadResult) {
    @Volatile
    private var loaded: LoadResult? = null

    /** Set when the last load failed or the config has errors; one sentence, no exception class. */
    @Volatile
    var error: String? = null
        private set

    val workspaceNames: List<String> get() = loaded?.let(RunConfigCheck::workspaceNames).orEmpty()

    fun workspace(name: String): Workspace? = loaded?.config?.workspaces?.firstOrNull { it.name == name }

    fun reload() {
        val result = try {
            loader()
        } catch (e: Exception) {
            loaded = null
            error = "Could not load the mutation config; check the config files and reopen this editor."
            return
        }
        loaded = result
        val count = result.errors.size
        error = when (count) {
            0 -> null
            1 -> "The mutation config has 1 error; fix it to see this workspace's options."
            else -> "The mutation config has $count errors; fix them to see this workspace's options."
        }
    }
}

/** The run-configuration editor's Nested choice; [stored] is the [RunSettings.nested] value it writes. */
enum class NestedChoice(private val label: String, val stored: Boolean?) {
    DEFAULT("Default", null),
    YES("Yes", true),
    NO("No", false),
    ;

    override fun toString() = label

    companion object {
        fun of(stored: Boolean?): NestedChoice = entries.first { it.stored == stored }

        /** A set Yes/No stays visible without the gate, so checkConfiguration can name the conflict. */
        fun visible(gate: Boolean, choice: NestedChoice?): Boolean = gate || (choice != null && choice != DEFAULT)
    }
}

/** One-line help shown under the run-configuration editor's fields. */
object RunEditorComments {
    const val TESTS = "Test files to run against each mutant, separated by ';'. Empty runs the tests related to the target."
    const val WORKSPACE = "The part of the project to mutate, as named in the config files."
    const val TARGET = "The file or folder to mutate. Load targets lists what the tool offers."
    const val SAMPLE = "Run only this many randomly chosen mutants per file. The selection can change between runs, so the score is an estimate. Empty uses the config's value, if any; otherwise all mutants run."
    const val NESTED = "Whether the target includes its subfolders. Default uses the config files' value."
    const val TIMEOUT = "Mutants slower than this count as Timeout (detected), so changing it can change the score. Empty uses the config files' value."
    const val JOBS = "How many mutants run at the same time. Empty uses the config files' value."
}

/** The run-configuration editor's field labels. They come from [ConfigLabels], so the settings page says the same. */
object RunEditorLabels {
    const val WORKSPACE = "Workspace:"
    const val TARGET = "Target:"
    const val TESTS = "Tests:"
    val SAMPLE = fieldLabel("sample")
    val NESTED = fieldLabel("nested")
    val TIMEOUT = fieldLabel("timeout")
    val JOBS = fieldLabel("jobs")

    private fun fieldLabel(key: String) = MutationTerms.label(ConfigLabels.forPointer("/workspaces/0/defaults/$key")!!.label)
}
