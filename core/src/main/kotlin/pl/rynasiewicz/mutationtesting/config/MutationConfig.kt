package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.JsonNode

/**
 * One configuration layer, or the merged result, as typed values. Every field is nullable because a
 * layer sets only what it overrides; the schema in [ConfigSchema.RESOURCE] says what is required
 * once the layers are merged. Property names must stay equal to the schema's (a test checks both ways).
 */
data class MutationConfig(
    @get:JsonProperty("\$schema") @field:JsonProperty("\$schema") val schema: String? = null,
    val configVersion: Int? = null,
    val protocolVersion: Int? = null,
    val workspaces: List<Workspace>? = null,
) {
    fun toJson(): JsonNode = ConfigJson.mapper.valueToTree(this)

    companion object {
        fun fromJson(tree: JsonNode): MutationConfig = ConfigJson.mapper.treeToValue(tree, MutationConfig::class.java)
    }
}

data class Workspace(
    val name: String? = null,
    val root: String? = null,
    val sources: SourceFiles? = null,
    val tests: TestFiles? = null,
    val adapter: Adapter? = null,
    val results: Results? = null,
    val storage: Storage? = null,
    val defaults: RunDefaults? = null,
    val timeouts: Timeouts? = null,
    val concurrency: Concurrency? = null,
    val watch: List<String>? = null,
    val prompts: Map<String, String>? = null,
    val tree: TreeOptions? = null,
    val output: OutputOptions? = null,
    val staleness: StalenessOptions? = null,
    val mutators: MutatorSelection? = null,
    /** Baseline test runs per shard, passed as `MUTATION_BASELINE_RUNS`; absent leaves the adapter default. */
    val baselineRuns: Int? = null,
    /**
     * Roots of other workspaces inside this one, relative to its root with `/`; derived when the
     * config is loaded ([NestedRoots]), never read from or written to a file.
     */
    @field:JsonIgnore @get:JsonIgnore val nestedRoots: List<String> = emptyList(),
) {
    fun toJson(): JsonNode = ConfigJson.mapper.valueToTree(this)
}

data class SourceFiles(val include: List<String>? = null, val exclude: List<String>? = null)

data class TestFiles(
    val include: List<String>? = null,
    val exclude: List<String>? = null,
    val naming: List<NamingEntry>? = null,
    val preset: String? = null,
    val learn: Boolean? = null,
    val always: List<String>? = null,
    val manifests: List<String>? = null,
)

data class Adapter(
    val prepare: List<String>? = null,
    val listTargets: List<String>? = null,
    val describe: List<String>? = null,
    val listImports: List<String>? = null,
    val run: List<String>? = null,
    val cleanup: List<String>? = null,
    val events: EventChannel? = null,
    val eventPrefix: String? = null,
    val reportRoot: String? = null,
    val mutatesInPlace: Boolean? = null,
    /** Whether a single-mutant run rewrites source files; absent, true for a `mutantTarget` adapter, else the value of [mutatesInPlace]. */
    val mutantRunMutatesInPlace: Boolean? = null,
    /** At most one run of the workspace at a time although the tool edits no file (it shares build output). */
    val exclusiveRun: Boolean? = null,
    /** The comment syntax the adapter reads for an inline ignore marker; absent, [IgnoreMarkerDialect.MUTATION_IGNORE]. */
    val ignoreMarkerDialect: IgnoreMarkerDialect? = null,
    /** The marker described in full (`configVersion` 2); wins over [ignoreMarkerDialect]. */
    val ignoreMarker: MarkerDescription? = null,
    /** The oldest adapter version (as `describe` reports it) this workspace works with; absent, no check. */
    val minAdapterVersion: String? = null,
    val capabilities: List<Capability>? = null,
    val env: Map<String, String>? = null,
    val windows: OsOverride? = null,
    val unix: OsOverride? = null,
)

/** The description of this adapter's inline ignore marker: [Adapter.ignoreMarker], else the short-hand's, else mutation-ignore's. */
fun Adapter.markerDescription(): MarkerDescription =
    ignoreMarker ?: MarkerDescription.of(ignoreMarkerDialect ?: IgnoreMarkerDialect.MUTATION_IGNORE)

data class OsOverride(
    /** Replaces the first element of every command this override does not give in full. */
    val executable: String? = null,
    val prepare: List<String>? = null,
    val listTargets: List<String>? = null,
    val describe: List<String>? = null,
    val listImports: List<String>? = null,
    val run: List<String>? = null,
    val cleanup: List<String>? = null,
    val env: Map<String, String>? = null,
)

data class Results(val statusMap: Map<ReportStatus, Display>? = null, val thresholds: Thresholds? = null)

/**
 * [break] is the CI gate: a score below it fails the run; absent means no gate. [coveredScore] picks the
 * denominator the gate uses: false (the default) all mutants, true only covered ones.
 */
data class Thresholds(
    val high: Int? = null,
    val low: Int? = null,
    val `break`: Int? = null,
    val coveredScore: Boolean? = null,
) {
    /** The CLI flags beat the configured values; a flag that is not given leaves the configured value. */
    fun withOverrides(breakFlag: Int? = null, coveredScoreFlag: Boolean? = null): Thresholds =
        copy(`break` = breakFlag ?: `break`, coveredScore = coveredScoreFlag ?: coveredScore)

    /** True when the gate scores on covered mutants only. */
    fun usesCoveredScore(): Boolean = coveredScore == true
}

data class Storage(val reports: String? = null, val reportName: String? = null, val keepRuns: Int? = null, val keepDays: Int? = null)

data class RunDefaults(val sample: Int? = null, val nested: Boolean? = null, val timeout: Int? = null, val jobs: Int? = null)

data class Timeouts(val listTargets: Int? = null, val describe: Int? = null, val listImports: Int? = null, val run: Int? = null)

/** [transitiveDepth] turns on the DEPS_MAYBE check, following imports that many levels; absent means off. */
data class StalenessOptions(val transitiveDepth: Int? = null)

/** Globs over mutator names, passed to an adapter declaring `mutatorSelection`; a mutator matching [exclude] is never used, even when it matches [include]. */
data class MutatorSelection(val include: List<String>? = null, val exclude: List<String>? = null) {
    /** True when neither list has an entry, so nothing is passed to the adapter. */
    @JsonIgnore
    fun isEmpty(): Boolean = include.isNullOrEmpty() && exclude.isNullOrEmpty()
}

data class Concurrency(val parallelRuns: Int? = null)

data class TreeOptions(val grouping: Grouping? = null, val defaultFilter: TreeFilter? = null)

data class OutputOptions(val noisePatterns: List<String>? = null)

enum class EventChannel {
    @JsonProperty("stdout") STDOUT,
    @JsonProperty("file") FILE,
}

/** How an inline ignore marker is written: dart_mutant's, PIT's mutator-id one, Stryker.NET's own comment, or StrykerJS's. */
enum class IgnoreMarkerDialect {
    @JsonProperty("mutation-ignore") MUTATION_IGNORE,
    @JsonProperty("pit") PIT,
    @JsonProperty("stryker") STRYKER,
    @JsonProperty("stryker-js") STRYKER_JS,
}

enum class Capability {
    @JsonProperty("sample") SAMPLE,
    @JsonProperty("nested") NESTED,
    @JsonProperty("testSelection") TEST_SELECTION,
    @JsonProperty("liveEvents") LIVE_EVENTS,
    @JsonProperty("fileTarget") FILE_TARGET,
    @JsonProperty("mutantTarget") MUTANT_TARGET,
    @JsonProperty("mutantTimeout") MUTANT_TIMEOUT,
    @JsonProperty("stableIds") STABLE_IDS,
    /** Honours `MUTATION_AUDIT=1`: tests ignored mutants and reports which ignores are no longer needed (ADR 0027). */
    @JsonProperty("audit") AUDIT,
    /** Reads `mutation-ignore.json` rules and inline markers (ADR 0027): the Ignore... action, ignore warnings and Audit run need it. */
    @JsonProperty("ignores") IGNORES,
    /** Honours `MUTATION_BASELINE_RUNS`: runs its tests unmutated that many times first, to flag flaky ones. */
    @JsonProperty("baselineRuns") BASELINE_RUNS,
    /** Runs `${jobs}` mutants at once without them disturbing each other, e.g. each job in its own worktree. */
    @JsonProperty("parallelJobs") PARALLEL_JOBS,
    /** Honours `MUTATION_CHANGED_LINES` (a JSON file of path to line ranges): drops mutants outside those lines before testing. */
    @JsonProperty("changedLines") CHANGED_LINES,
    /** Honours `MUTATION_MUTATORS` (JSON `{"include":[globs],"exclude":[globs]}` over mutator names): excluded mutants are never generated. */
    @JsonProperty("mutatorSelection") MUTATOR_SELECTION;

    /** The name the config and an adapter descriptor spell it with: its `@JsonProperty`, the one place it is written. */
    val wireName: String get() = Capability::class.java.getField(name).getAnnotation(JsonProperty::class.java).value
}

/** Final-report statuses of the Stryker mutation-testing-report-schema; Pending never reaches a final report. */
enum class ReportStatus { Killed, Survived, NoCoverage, Timeout, CompileError, RuntimeError, Ignored }

/** How a status shows in the test tree. */
enum class Display {
    @JsonProperty("passed") PASSED,
    @JsonProperty("failed") FAILED,
    @JsonProperty("ignored") IGNORED,
}

enum class Grouping {
    @JsonProperty("file") FILE,
    @JsonProperty("directory") DIRECTORY,
}

enum class TreeFilter {
    @JsonProperty("all") ALL,
    @JsonProperty("failed") FAILED,
}
