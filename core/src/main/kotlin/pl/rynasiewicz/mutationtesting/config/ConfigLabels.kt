package pl.rynasiewicz.mutationtesting.config

import pl.rynasiewicz.mutationtesting.MutationTerms

/** The sections of a workspace on the settings page, in display order. */
enum class ConfigGroup(val title: String) {
    RUN_DEFAULTS("Run defaults"),
    FILES("Files"),
    MUTATION_TOOL("Mutation tool"),
    AI_PROMPTS("AI prompts"),
    VERSION_INFO("Version info"),
    ADVANCED("Advanced"),
}

/**
 * How one config setting reads to a person. [pattern] is a JSON pointer where `*` stands for exactly
 * one segment, such as a workspace index or a map key. A label is sentence case with no colon: the
 * UI adds it.
 */
data class ConfigLabel(
    val pattern: String,
    val label: String,
    val unit: String?,
    val help: String,
    val group: ConfigGroup,
    val order: Int,
) {
    private val segments = pattern.split('/')

    fun matches(pointer: String): Boolean {
        val actual = pointer.split('/')
        return actual.size == segments.size && segments.indices.all { segments[it] == "*" || segments[it] == actual[it] }
    }
}

/** The catalogue of [ConfigLabel]s. A config key without an entry fails ConfigLabelsTest, so none ships unlabelled. */
object ConfigLabels {
    private const val SECONDS = "seconds"
    private const val COMMAND = "A command, run without a shell. Each element is one argument."
    private const val OS_ONLY = "Used instead of the general setting on this operating system."
    private const val WS = "/workspaces/*"

    val entries: List<ConfigLabel> = buildList {
        fun add(path: String, label: String, help: String, group: ConfigGroup, unit: String? = null) {
            val pattern = if (path.startsWith("/")) path else "$WS/$path"
            add(ConfigLabel(pattern, label, unit, help, group, size))
        }

        add("defaults/timeout", MutationTerms.PER_MUTANT_TIMEOUT, "A mutant whose tests run longer than this is stopped and counted as Timeout (detected).", ConfigGroup.RUN_DEFAULTS, SECONDS)
        add("defaults/jobs", MutationTerms.PARALLEL_JOBS, "How many mutants run at the same time.", ConfigGroup.RUN_DEFAULTS)
        add("defaults/sample", "Mutant sample", "Run only this many randomly chosen mutants per file. The selection can change between runs, so the score is an estimate. Empty runs all mutants.", ConfigGroup.RUN_DEFAULTS, "mutants")
        add("defaults/nested", "Include subfolders", "Also mutate the subfolders of the chosen folder.", ConfigGroup.RUN_DEFAULTS)
        add("results/thresholds/high", "High score threshold", "A score at or above this shows as good.", ConfigGroup.RUN_DEFAULTS, "%")
        add("results/thresholds/low", "Low score threshold", "A score below this shows as poor.", ConfigGroup.RUN_DEFAULTS, "%")
        add("results/thresholds/break", "Break score threshold", "A run scoring below this fails with a non-zero exit. Empty means no gate.", ConfigGroup.RUN_DEFAULTS, "%")
        add("results/thresholds/coveredScore", "Gate on covered score", "Score the gate on covered mutants only instead of all mutants.", ConfigGroup.RUN_DEFAULTS)

        add("name", "Workspace name", "Identifies the workspace across the config files.", ConfigGroup.FILES)
        add("root", "Workspace root", "The folder this workspace covers.", ConfigGroup.FILES)
        add("sources/include", "Source files to mutate", "Glob patterns for the files that are mutated.", ConfigGroup.FILES)
        add("sources/exclude", "Source files to skip", "Glob patterns for files that are never mutated.", ConfigGroup.FILES)
        add("tests/include", "Test files", "Glob patterns for the test files.", ConfigGroup.FILES)
        add("tests/exclude", "Test files to skip", "Glob patterns for test files that are ignored.", ConfigGroup.FILES)
        add("tests/preset", "Test naming preset", "A built-in rule that pairs a source file with its tests.", ConfigGroup.FILES)
        add("tests/naming", "Test naming patterns", "Patterns that pair a source file with its tests; they replace the preset.", ConfigGroup.FILES)
        add("tests/naming/*/source", "Naming rule source", "The source-side pattern of one naming rule.", ConfigGroup.FILES)
        add("tests/naming/*/test", "Naming rule test", "The test-side pattern of one naming rule.", ConfigGroup.FILES)
        add("tests/learn", "Learn related tests from reports", "Remember which tests killed or covered a mutant and use them for the next run.", ConfigGroup.FILES)
        add("tests/always", "Tests that always run", "Test files run for every mutant.", ConfigGroup.FILES)
        add("tests/manifests", "Test manifests", "Files that list tests to run.", ConfigGroup.FILES)
        add("storage/reports", "Report folder", "Where run reports are saved, relative to the workspace root.", ConfigGroup.FILES)
        add("storage/reportName", "Report file name", "The report file name; {runId} is a sortable timestamp.", ConfigGroup.FILES)
        add("storage/keepRuns", "Runs to keep", "Older runs are deleted past this number.", ConfigGroup.FILES, "runs")
        add("storage/keepDays", "Days to keep runs", "Runs older than this are deleted.", ConfigGroup.FILES, "days")
        add("watch", "Files that mark results stale", "Changes to these files make earlier results out of date.", ConfigGroup.FILES)
        add("output/noisePatterns", "Output lines to hide", "Regular expressions for tool output lines that are not shown.", ConfigGroup.FILES)

        add("adapter/run", "Run command", COMMAND, ConfigGroup.MUTATION_TOOL)
        add("adapter/prepare", "Prepare command", COMMAND, ConfigGroup.MUTATION_TOOL)
        add("adapter/listTargets", "List targets command", COMMAND, ConfigGroup.MUTATION_TOOL)
        add("adapter/describe", "Describe command", COMMAND, ConfigGroup.MUTATION_TOOL)
        add("adapter/listImports", "List imports command", COMMAND, ConfigGroup.MUTATION_TOOL)
        add("adapter/cleanup", "Cleanup command", COMMAND, ConfigGroup.MUTATION_TOOL)
        add("adapter/events", "Where run events appear", "Prefixed stdout lines, or a file.", ConfigGroup.MUTATION_TOOL)
        add("adapter/eventPrefix", "Event line prefix", "Marks an event line in the tool's output.", ConfigGroup.MUTATION_TOOL)
        add("adapter/reportRoot", "Report root", "The folder the report's file paths are relative to.", ConfigGroup.MUTATION_TOOL)
        add("adapter/mutatesInPlace", "Edits source files in place", "The tool rewrites your files, so they are restored after a run and one run goes at a time.", ConfigGroup.MUTATION_TOOL)
        add("adapter/mutantRunMutatesInPlace", "Edits source files for one mutant", "Whether re-running a single mutant rewrites your files; unset, it follows 'Edits source files in place'.", ConfigGroup.MUTATION_TOOL)
        add("adapter/exclusiveRun", "One run at a time", "The tool shares build output between runs, so one run of the workspace goes at a time.", ConfigGroup.MUTATION_TOOL)
        add("adapter/ignoreMarkerDialect", "Inline ignore comment style", "Which comment the Ignore... action writes: mutation-ignore, PIT's, Stryker.NET's, or StrykerJS's.", ConfigGroup.MUTATION_TOOL)
        add("adapter/ignoreMarker/commentPrefix", "Marker comment prefix", "The comment up to where the filter goes, e.g. // Stryker disable once.", ConfigGroup.MUTATION_TOOL)
        add("adapter/ignoreMarker/reasonSeparator", "Marker reason separator", "What sits between the filter and the reason, e.g. ' : '.", ConfigGroup.MUTATION_TOOL)
        add("adapter/ignoreMarker/filterSource", "Marker filter source", "Where the filter comes from: the mutant's diff, the mutator id, or the adapter's ignoreMarkerFilter.", ConfigGroup.MUTATION_TOOL)
        add("adapter/ignoreMarker/filterRequired", "Marker needs a filter", "A mutant without a usable filter gets no marker; off, the marker is written without one.", ConfigGroup.MUTATION_TOOL)
        add("adapter/ignoreMarker/forbiddenChars", "Marker forbidden characters", "Characters a filter may not contain; they must cover the separator and line breaks.", ConfigGroup.MUTATION_TOOL)
        add("adapter/ignoreMarker/whitespace", "Marker filter whitespace", "none: no whitespace in a filter; inner: spaces inside are fine.", ConfigGroup.MUTATION_TOOL)
        add("adapter/minAdapterVersion", "Oldest adapter version", "A run refuses to start when the adapter reports an older version, or none.", ConfigGroup.MUTATION_TOOL)
        add("adapter/capabilities", "Tool capabilities", "What the tool supports; this decides which options are shown.", ConfigGroup.MUTATION_TOOL)
        add("adapter/env/*", "Environment variable", "Set for every tool command.", ConfigGroup.MUTATION_TOOL)
        add("adapter/*/executable", "Program replacement", OS_ONLY, ConfigGroup.MUTATION_TOOL)
        add("adapter/*/run", "Run command", OS_ONLY, ConfigGroup.MUTATION_TOOL)
        add("adapter/*/prepare", "Prepare command", OS_ONLY, ConfigGroup.MUTATION_TOOL)
        add("adapter/*/listTargets", "List targets command", OS_ONLY, ConfigGroup.MUTATION_TOOL)
        add("adapter/*/describe", "Describe command", OS_ONLY, ConfigGroup.MUTATION_TOOL)
        add("adapter/*/listImports", "List imports command", OS_ONLY, ConfigGroup.MUTATION_TOOL)
        add("adapter/*/cleanup", "Cleanup command", OS_ONLY, ConfigGroup.MUTATION_TOOL)
        add("adapter/*/env/*", "Environment variable", OS_ONLY, ConfigGroup.MUTATION_TOOL)
        add("timeouts/listTargets", "List targets time limit", "A command that runs longer is stopped.", ConfigGroup.MUTATION_TOOL, SECONDS)
        add("timeouts/describe", "Describe time limit", "A command that runs longer is stopped.", ConfigGroup.MUTATION_TOOL, SECONDS)
        add("timeouts/listImports", "List imports time limit", "A command that runs longer is stopped.", ConfigGroup.MUTATION_TOOL, SECONDS)
        add("timeouts/run", "Run time limit", "A whole run that takes longer is stopped.", ConfigGroup.MUTATION_TOOL, SECONDS)
        add("concurrency/parallelRuns", "Runs at the same time", "How many runs may be active at once.", ConfigGroup.MUTATION_TOOL)
        add("results/statusMap/*", "Status display", "How a report status shows in the test tree. The score does not change.", ConfigGroup.MUTATION_TOOL)
        add("staleness/transitiveDepth", "Import depth for stale results", "How many import levels are followed to find results that may be out of date.", ConfigGroup.MUTATION_TOOL, "levels")
        add("mutators/include", "Mutators to use", "Glob patterns over mutator names; empty means all. Needs a tool that supports mutator selection.", ConfigGroup.MUTATION_TOOL)
        add("mutators/exclude", "Mutators to skip", "Glob patterns over mutator names that are never used, even when included.", ConfigGroup.MUTATION_TOOL)
        add("baselineRuns", "Unmutated test runs", "How many times each shard runs its tests unmutated before mutants are tested; more than one shows flaky tests. Absent leaves the adapter default (dart_mutant 2, PIT and Stryker.NET 1, otherwise the adapter's own default). Only an adapter that declares the baselineRuns capability honours it; the others ignore it.", ConfigGroup.MUTATION_TOOL, "runs")
        add("tree/grouping", "Group mutants by", "How the results tree groups mutants.", ConfigGroup.MUTATION_TOOL)
        add("tree/defaultFilter", "Show mutants", "Which mutants the results tree shows first.", ConfigGroup.MUTATION_TOOL)

        add("prompts/*", "Prompt", "A Copy as Prompt template.", ConfigGroup.AI_PROMPTS)

        add("/configVersion", "Config format version", "The version of the config file format.", ConfigGroup.VERSION_INFO)
        add("/protocolVersion", "Adapter protocol version", "The version of the protocol the tool speaks.", ConfigGroup.VERSION_INFO)
        add("/\$schema", "Editor schema", "Points editors at the config schema.", ConfigGroup.VERSION_INFO)
    }

    /** The entry for [pointer], or null when the key has none. */
    fun forPointer(pointer: String): ConfigLabel? = entries.firstOrNull { it.matches(pointer) }
}
