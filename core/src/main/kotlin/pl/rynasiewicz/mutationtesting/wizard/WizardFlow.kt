package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import pl.rynasiewicz.mutationtesting.config.BuiltInDefaults
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigMerge
import pl.rynasiewicz.mutationtesting.config.ConfigVersionGuard
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.controller.AdapterStamp
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * The wizard's state behind its dialog: workspaces, then prerequisites, then settings, then a preview
 * of every file. It
 * reads the project but writes nothing until [finish], so cancelling at any step leaves the project
 * as it was.
 */
class WizardFlow(
    private val projectRoot: Path,
    private val descriptors: List<AdapterDescriptor>,
    mainRoot: Path?,
    cores: Int = Runtime.getRuntime().availableProcessors(),
    private val writeFile: (Path, String) -> Unit = ::atomicWrite,
    private val probe: VersionProbe = VersionProbe.process(),
    private val os: Os = Os.current(),
    private val extractAdapter: (AdapterTarget) -> ExtractionResult = { AdapterExtraction.extract(it.workspaceRoot, it.descriptor, it.contents) },
    private val trusted: () -> Boolean = { false },
    private val detected: WorkspaceDetection.Detected = WorkspaceDetection.detect(projectRoot, descriptors, mainRoot),
) {
    enum class Step { WORKSPACES, PREREQUISITES, SETTINGS, PREVIEW }

    /**
     * One workspace row; a null [descriptor] is a custom adapter finished by hand. A [preserved] row is a workspace
     * already in the committed config that detection did not propose: it is written back as it is, unless unchecked.
     */
    class Row internal constructor(
        val name: String,
        val root: String,
        val descriptor: AdapterDescriptor?,
        checked: Boolean,
        internal val preserved: JsonNode? = null,
    ) {
        var checked: Boolean = checked
            internal set
    }

    /** One written workspace and the descriptor it was generated from; null for a custom adapter. */
    data class FinishedWorkspace(val name: String, val descriptor: AdapterDescriptor?)

    /**
     * What [finish] wrote; [manualMerges] are adapters left for the user to merge by hand. A
     * [failure] stopped the writes part-way: [notWritten] lists the files it left untouched. [refused]
     * means the project changed since the preview, nothing was written and [preview] is re-planned.
     */
    data class Finished(
        val written: List<Path>,
        val manualMerges: List<ManualMerge>,
        val custom: Boolean,
        val workspaces: List<FinishedWorkspace> = emptyList(),
        val failure: String? = null,
        val notWritten: List<Path> = emptyList(),
        val refused: Boolean = false,
    )

    private val answers = mutableMapOf<Row, MutableMap<String, String>>()
    private val asked = mutableMapOf<Row, List<Question>>()
    private val timeouts = mutableMapOf<Row, Int>()

    val rows: MutableList<Row> = rowsFor(detected, existingWorkspaces()).toMutableList()
    val skipped: List<SkippedRoot> get() = detected.skipped
    val fallbacks: List<WorkspaceDetection.Fallback> get() = detected.fallbacks
    val available: List<AdapterDescriptor> get() = descriptors

    var step: Step = Step.WORKSPACES
        private set
    var jobs: Int = ConfigGenerator.defaultJobs(cores)

    /**
     * Built on entering [Step.PREREQUISITES] from the workspaces checked then; null before, or when the
     * check threw (then [prerequisiteNote] says why). Warn only.
     */
    var prerequisites: PrerequisiteGuide? = null
        private set

    /** Shown on [Step.PREREQUISITES] when no checked workspace has a bundled descriptor. */
    val prerequisiteNote: String?
        get() = prerequisiteError ?: if (checked().none { it.descriptor != null }) NO_BUNDLED_DESCRIPTOR else null
    private var prerequisiteError: String? = null

    /** Computed on entering the last step before [Step.PREVIEW], and again entering it; null before. */
    var preview: RegenerateDiff.Result? = null
        private set
    private var generated: GeneratedConfig? = null
    private var generationError: String? = null

    init {
        rows.forEach(::prefill)
    }

    fun setChecked(row: Row, checked: Boolean) {
        row.checked = checked
    }

    fun addManual(descriptor: AdapterDescriptor, root: String): Row = add(Row(nameFor(root), root, descriptor, true))

    fun addCustom(name: String, root: String): Row = add(Row(name, root, null, true))

    private fun add(row: Row): Row {
        rows += row
        prefill(row)
        return row
    }

    private fun nameFor(root: String): String =
        if (root == ".") projectRoot.fileName?.toString() ?: "project" else root.trimEnd('/').substringAfterLast('/')

    private fun prefill(row: Row) {
        val descriptor = row.descriptor ?: return
        answers[row] = DescriptorWorkspace.defaultAnswers(descriptor, projectRoot.resolve(row.root)).toMutableMap()
        asked[row] = DescriptorWorkspace.askedQuestions(descriptor, projectRoot.resolve(row.root))
        descriptor.workspace.path("defaults").path("timeout").takeIf { it.isInt }?.let { timeouts[row] = it.asInt() }
    }

    fun checked(): List<Row> = rows.filter { it.checked }

    fun answer(row: Row, id: String): String = answers[row]?.get(id).orEmpty()

    /** The questions shown for [row], found when it was added; an unasked one keeps its empty prefill. */
    fun questions(row: Row): List<Question> = asked[row].orEmpty()

    fun setAnswer(row: Row, id: String, value: String) {
        answers.getOrPut(row) { mutableMapOf() }[id] = value
        if (step == Step.SETTINGS) replan()
    }

    /** Whether any checked workspace has a question only the user can answer; otherwise [Step.SETTINGS] is skipped. */
    fun hasSettings(): Boolean = checked().any { questions(it).isNotEmpty() }

    /** The step just before the preview: the one Finish is offered on when the preview is skipped. */
    private fun lastBeforePreview(): Step = if (hasSettings()) Step.SETTINGS else Step.PREREQUISITES

    /** The changes worth showing: a real edit or removal, never a new file or one whose lines are unchanged. */
    val displayedChanges: List<FileChange>
        get() = (preview as? RegenerateDiff.Result.Preview)?.changes.orEmpty().filter(::isRealChange)

    private fun isRealChange(c: FileChange): Boolean {
        val before = c.before ?: return false
        return c.binary || c.after == null || before.lines() != c.after.lines()
    }

    /** True on the last step before the preview when the plan has nothing to show, so the preview step is left out. */
    private fun skipsPreview(): Boolean {
        val p = preview as? RegenerateDiff.Result.Preview ?: return false
        return step == lastBeforePreview() && generated != null && generationError == null &&
            displayedChanges.isEmpty() && p.warnings.isEmpty() && p.manualMerges.isEmpty()
    }

    /** Generates the config and plans the writes; on a refusal sets [generationError] and clears the plan. */
    private fun replan() {
        generationError = null
        generated = null
        preview = null
        if (settingsErrors().isNotEmpty()) return
        val config = when (val generation = ConfigGenerator.generate(model(), existingLocal())) {
            is GeneratedConfig -> generation
            is Generation.Refused -> {
                generationError = generation.message
                return
            }
        }
        generated = config
        preview = RegenerateDiff.plan(projectRoot, config, adapterTargets())
    }

    /** Whether any checked workspace's adapter declares parallel jobs, so the jobs question is shown. */
    fun asksJobs(): Boolean = checked().any { row -> row.descriptor?.let(ConfigGenerator::asksJobs) == true }

    /** The timeout asked for [row], or null when its adapter does not enforce one. */
    fun timeout(row: Row): Int? = row.descriptor?.takeIf(ConfigGenerator::asksTimeout)?.let { timeouts[row] }

    fun setTimeout(row: Row, seconds: Int) {
        timeouts[row] = seconds
        if (step == lastBeforePreview()) replan()
    }

    /** Why the current step cannot go on; empty when it can. */
    fun errors(): List<String> = when (step) {
        Step.WORKSPACES -> workspaceErrors()
        Step.PREREQUISITES -> if (hasSettings()) emptyList() else listOfNotNull(generationError)
        Step.SETTINGS -> settingsErrors() + listOfNotNull(generationError)
        Step.PREVIEW -> when (val p = preview) {
            is RegenerateDiff.Result.Refused -> listOf(p.message)
            else -> emptyList()
        }
    }

    private fun workspaceErrors(): List<String> {
        val chosen = checked()
        if (chosen.isEmpty()) return listOf("Choose at least one workspace.")
        val names = chosen.groupingBy { it.name }.eachCount().filterValues { it > 1 }.keys.map { "Two workspaces are named $it." }
        return names + overlaps().errors
    }

    /** Nested workspaces the current step allows, shown as information; empty off the workspaces step. */
    fun notes(): List<String> = if (step == Step.WORKSPACES) overlaps().notes else emptyList()

    private fun overlaps() = WorkspaceDetection.overlaps(checked().map { WorkspaceDetection.Selected(it.name, it.root, it.descriptor) })

    private fun settingsErrors(): List<String> {
        val errors = mutableListOf<String>()
        if (asksJobs() && jobs < 1) errors += "Jobs must be at least 1."
        for (row in checked()) {
            questions(row).forEach { q -> if (answer(row, q.id).isBlank()) errors += "${row.name}: ${q.label} is required." }
            timeout(row)?.let { if (it < 1) errors += "${row.name}: timeout must be at least 1 second." }
        }
        return errors
    }

    fun canNext(): Boolean = step != Step.PREVIEW && errors().isEmpty() && !skipsPreview()

    fun canFinish(): Boolean =
        (step == Step.PREVIEW && preview is RegenerateDiff.Result.Preview) ||
            (errors().isEmpty() && skipsPreview())

    fun next() {
        if (!canNext()) return
        when (step) {
            Step.WORKSPACES -> {
                val workspaces = checked().mapNotNull { row ->
                    row.descriptor?.let { PrerequisiteGuide.Workspace(row.name, projectRoot.resolve(row.root), it) }
                }
                prerequisiteError = null
                prerequisites = try {
                    PrerequisiteGuide(workspaces, os, probe, trusted)
                } catch (e: Exception) {
                    prerequisiteError = "Prerequisites could not be checked: ${e.message ?: e}"
                    null
                }
                step = Step.PREREQUISITES
                if (!hasSettings()) replan()
            }
            Step.PREREQUISITES -> {
                replan()
                if (generationError != null) return
                if (hasSettings()) step = Step.SETTINGS else step = Step.PREVIEW
                if (step == Step.SETTINGS) replan()
            }
            Step.SETTINGS -> {
                replan()
                if (generationError == null) step = Step.PREVIEW
            }
            Step.PREVIEW -> Unit
        }
    }

    fun back() {
        step = when (step) {
            Step.WORKSPACES, Step.PREREQUISITES -> Step.WORKSPACES
            Step.SETTINGS -> Step.PREREQUISITES
            Step.PREVIEW -> lastBeforePreview()
        }
        generationError = null
        if (step == lastBeforePreview()) replan()
    }

    /**
     * The Preview step's prerequisite notes, read from the guide's rows as they are now (no process is
     * started): a row still being checked reads "Checking…". Warn only; the same check runs after Finish.
     */
    fun prerequisiteNotes(): List<String> =
        listOfNotNull(prerequisiteError) + PrerequisiteReport.previewNotes(prerequisites?.rows.orEmpty())

    /** The full config the generator splits: every built-in default, plus the asked values. */
    private fun model(): ObjectNode {
        val workspaces = ConfigJson.mapper.createArrayNode()
        for (row in checked()) {
            val raw = row.preserved?.deepCopy()
                ?: row.descriptor?.let { DescriptorWorkspace.generate(it, row.name, row.root, answers[row].orEmpty()) }
                ?: CustomAdapterSkeleton.create(row.name, row.root).workspace
            val wrapper = ConfigJson.mapper.createObjectNode().also { it.putArray("workspaces").add(raw) }
            val workspace = ConfigMerge.merge(BuiltInDefaults.tree, listOf(wrapper))["workspaces"][0] as ObjectNode
            val defaults = workspace.with("defaults").put("jobs", jobs)
            timeout(row)?.let { defaults.put("timeout", it) }
            workspaces.add(workspace)
        }
        return ConfigJson.mapper.createObjectNode()
            .put("configVersion", ConfigVersionGuard.CURRENT)
            .put("protocolVersion", 1)
            .also { it.set<ObjectNode>("workspaces", workspaces) }
    }

    /** The workspaces of the committed config on disk, which a re-run keeps; empty when absent or unreadable. */
    private fun existingWorkspaces(): List<JsonNode> = try {
        projectRoot.resolve(ConfigFiles.COMMITTED).takeIf(Files::isRegularFile)
            ?.let { ConfigJson.read(Files.readString(it)).path("workspaces").toList() }.orEmpty()
    } catch (e: JsonProcessingException) {
        emptyList()
    } catch (e: java.io.IOException) {
        emptyList()
    }

    /** The local overrides on disk, which a re-run keeps; null when absent or unreadable (the preview then refuses an unreadable file). */
    private fun existingLocal(): JsonNode? = try {
        projectRoot.resolve(ConfigFiles.LOCAL).takeIf(Files::isRegularFile)?.let { ConfigJson.read(Files.readString(it)) }
    } catch (e: JsonProcessingException) {
        null
    } catch (e: java.io.IOException) {
        null
    }

    private fun adapterTargets(): List<AdapterTarget> = checked().mapNotNull { row ->
        row.descriptor?.let { AdapterTarget(projectRoot.resolve(row.root), it) }
    }

    /**
     * Writes everything the preview showed: the adapters (an edited copy is left for a manual merge),
     * the `.gitignore` entry, then both config files last, so a config never points at an adapter
     * that failed to land. Each file is replaced atomically. The plan is recomputed first and the
     * writes refused when it differs from the preview shown. Only valid on the preview step.
     */
    fun finish(): Finished {
        val config = generated
        check(canFinish() && config != null) { "finish is only valid on the preview step" }
        val chosen = checked()
        val custom = chosen.any { it.descriptor == null && it.preserved == null }
        val workspaces = chosen.map { FinishedWorkspace(it.name, it.descriptor) }
        val replanned = RegenerateDiff.plan(projectRoot, config, adapterTargets())
        if (replanned != preview) {
            preview = replanned
            return Finished(emptyList(), emptyList(), custom, workspaces, REFUSED_CHANGED, refused = true)
        }
        val merges = mutableListOf<ManualMerge>()
        val written = mutableListOf<Path>()
        val gitignore = projectRoot.resolve(".gitignore")
        val files = listOfNotNull(
            GitIgnoreEntry.apply(
                if (Files.isRegularFile(gitignore)) Files.readString(gitignore) else null,
                chosen.flatMap { it.descriptor?.gitignore.orEmpty() },
            )?.let { gitignore to it },
            rendered(ConfigFiles.COMMITTED, config.committed),
            rendered(ConfigFiles.LOCAL, config.local),
        )
        val targets = adapterTargets().distinctBy { it.workspaceRoot to it.descriptor.adapter }
        val handled = mutableSetOf<Path>()
        try {
            for (target in targets) {
                when (val result = extractAdapter(target)) {
                    is ExtractionResult.Extracted -> written.add(result.dir)
                    is ExtractionResult.ManualMerge -> merges += ManualMerge(target.descriptor.adapter, result.dir, result.reason)
                }
                handled.add(adapterDir(target))
            }
            for ((file, text) in files) {
                writeFile(file, text)
                written.add(file)
            }
        } catch (e: Exception) {
            val notWritten = targets.map(::adapterDir).filter { it !in handled } + files.map { it.first }.filter { it !in written }
            return Finished(written, merges, custom, workspaces, e.message ?: e.toString(), notWritten)
        }
        return Finished(written, merges, custom, workspaces)
    }

    private fun rendered(name: String, config: JsonNode): Pair<Path, String> {
        val file = projectRoot.resolve(name)
        return file to RegenerateDiff.render(config, if (Files.isRegularFile(file)) Files.readString(file) else null)
    }

    private fun adapterDir(target: AdapterTarget): Path = AdapterStamp.path(target.workspaceRoot, target.descriptor.adapter).parent

    /** How the workspace scan that precedes the wizard ended. */
    sealed interface Scan {
        data object Cancelled : Scan
        data class Failed(val error: Throwable) : Scan
        data class Ready(val detected: WorkspaceDetection.Detected) : Scan
    }

    companion object {
        /**
         * The rows of a re-run: a proposal at the root of an existing workspace keeps that workspace's name (history and
         * local overrides are keyed by it), and an existing workspace nothing was proposed for stays as a preserved row.
         * Removing one is then a choice, never a side effect.
         */
        internal fun rowsFor(detected: WorkspaceDetection.Detected, existing: List<JsonNode>): List<Row> {
            val unmatched = existing.filter { it.path("name").isTextual && it.path("root").isTextual }.toMutableList()
            val rows = detected.proposals.map { proposal ->
                val match = unmatched.firstOrNull { it.path("root").asText() == proposal.root }?.also { unmatched.remove(it) }
                Row(match?.path("name")?.asText() ?: proposal.name, proposal.root, proposal.descriptor, proposal.checked)
            }
            val taken = rows.map { it.name }.toSet()
            return rows + unmatched.filter { it.path("name").asText() !in taken }
                .map { Row(it.path("name").asText(), it.path("root").asText(), null, true, preserved = it) }
        }

        const val SCAN_FAILED = "The project could not be scanned for workspaces, so the wizard was not opened. Check that the project folder is readable and try again."

        /** Runs [detect], turning a cancellation into [Scan.Cancelled] and any other failure into [Scan.Failed]. */
        fun scan(detect: () -> WorkspaceDetection.Detected): Scan = try {
            Scan.Ready(detect())
        } catch (_: java.util.concurrent.CancellationException) {
            Scan.Cancelled
        } catch (e: Exception) {
            Scan.Failed(e)
        }

        /**
         * Acts on a finished [scan]: opens the wizard on its rows, reports a failure as a plain headline
         * plus technical details, and does nothing when it was cancelled.
         */
        fun launch(scan: Scan, open: (WorkspaceDetection.Detected) -> Unit, error: (headline: String, details: String) -> Unit) {
            when (scan) {
                Scan.Cancelled -> Unit
                is Scan.Failed -> error(SCAN_FAILED, scan.error.stackTraceToString())
                is Scan.Ready -> open(scan.detected)
            }
        }

        const val NO_BUNDLED_DESCRIPTOR = "No checked workspace has a bundled descriptor, so there are no prerequisites to check."

        const val REFUSED_CHANGED = "The project changed since the preview was shown; review the updated preview and finish again."

        /**
         * `.mutation-controller.tmp-<file name>`, so every file [finish] writes, `.gitignore` included,
         * leaves a temp name [GitIgnoreEntry.TEMP_PATTERN] matches.
         */
        fun tempPrefix(file: Path): String = ".mutation-controller.tmp-${file.fileName}"

        const val TEMP_SUFFIX = ".tmp"

        /** Writes [text] to a sibling temp file, then moves it over [file] in one step. */
        fun atomicWrite(file: Path, text: String) {
            val temp = Files.createTempFile(file.toAbsolutePath().parent, tempPrefix(file), TEMP_SUFFIX)
            try {
                Files.writeString(temp, text)
                try {
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                Files.deleteIfExists(temp)
            }
        }
    }
}
