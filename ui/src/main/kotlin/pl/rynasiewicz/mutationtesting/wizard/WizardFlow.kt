package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.node.ObjectNode
import pl.rynasiewicz.mutationtesting.config.BuiltInDefaults
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigMerge
import pl.rynasiewicz.mutationtesting.config.ConfigVersionGuard
import java.nio.file.Files
import java.nio.file.Path

/**
 * The wizard's state behind its dialog: workspaces, then settings, then a preview of every file. It
 * reads the project but writes nothing until [finish], so cancelling at any step leaves the project
 * as it was.
 */
class WizardFlow(
    private val projectRoot: Path,
    private val descriptors: List<AdapterDescriptor>,
    mainRoot: Path?,
    cores: Int = Runtime.getRuntime().availableProcessors(),
) {
    enum class Step { WORKSPACES, SETTINGS, PREVIEW }

    /** One workspace row; a null [descriptor] is a custom adapter finished by hand. */
    class Row internal constructor(val name: String, val root: String, val descriptor: AdapterDescriptor?, checked: Boolean) {
        var checked: Boolean = checked
            internal set
    }

    /** One written workspace and the descriptor it was generated from; null for a custom adapter. */
    data class FinishedWorkspace(val name: String, val descriptor: AdapterDescriptor?)

    /** What [finish] wrote; [manualMerges] are adapters left for the user to merge by hand. */
    data class Finished(
        val written: List<Path>,
        val manualMerges: List<ManualMerge>,
        val custom: Boolean,
        val workspaces: List<FinishedWorkspace> = emptyList(),
    )

    private val detected = WorkspaceDetection.detect(projectRoot, descriptors, mainRoot)
    private val answers = mutableMapOf<Row, MutableMap<String, String>>()
    private val timeouts = mutableMapOf<Row, Int>()

    val rows: MutableList<Row> = detected.proposals.map { Row(it.name, it.root, it.descriptor, it.checked) }.toMutableList()
    val skipped: List<SkippedRoot> get() = detected.skipped
    val fallbacks: List<WorkspaceDetection.Fallback> get() = detected.fallbacks
    val available: List<AdapterDescriptor> get() = descriptors

    var step: Step = Step.WORKSPACES
        private set
    var jobs: Int = ConfigGenerator.defaultJobs(cores)

    /** Computed on entering [Step.PREVIEW]; null before. */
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
        descriptor.workspace.path("defaults").path("timeout").takeIf { it.isInt }?.let { timeouts[row] = it.asInt() }
    }

    fun checked(): List<Row> = rows.filter { it.checked }

    fun answer(row: Row, id: String): String = answers[row]?.get(id).orEmpty()

    fun setAnswer(row: Row, id: String, value: String) {
        answers.getOrPut(row) { mutableMapOf() }[id] = value
    }

    /** The timeout asked for [row], or null when its adapter does not enforce one. */
    fun timeout(row: Row): Int? = row.descriptor?.takeIf(ConfigGenerator::asksTimeout)?.let { timeouts[row] }

    fun setTimeout(row: Row, seconds: Int) {
        timeouts[row] = seconds
    }

    /** Why the current step cannot go on; empty when it can. */
    fun errors(): List<String> = when (step) {
        Step.WORKSPACES -> workspaceErrors()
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
        val overlaps = WorkspaceDetection.overlaps(chosen.map { WorkspaceProposal(it.name, it.root, it.descriptor ?: descriptors.first(), true) })
        return names + overlaps
    }

    private fun settingsErrors(): List<String> {
        val errors = mutableListOf<String>()
        if (jobs < 1) errors += "Jobs must be at least 1."
        for (row in checked()) {
            row.descriptor?.questions?.forEach { q -> if (answer(row, q.id).isBlank()) errors += "${row.name}: ${q.label} is required." }
            timeout(row)?.let { if (it < 1) errors += "${row.name}: timeout must be at least 1 second." }
        }
        return errors
    }

    fun canNext(): Boolean = step != Step.PREVIEW && errors().isEmpty()

    fun canFinish(): Boolean = step == Step.PREVIEW && preview is RegenerateDiff.Result.Preview

    fun next() {
        if (!canNext()) return
        when (step) {
            Step.WORKSPACES -> step = Step.SETTINGS
            Step.SETTINGS -> {
                generationError = null
                val config = when (val generation = ConfigGenerator.generate(model())) {
                    is GeneratedConfig -> generation
                    is Generation.Refused -> {
                        generationError = generation.message
                        return
                    }
                }
                generated = config
                preview = RegenerateDiff.plan(projectRoot, config, adapterTargets())
                step = Step.PREVIEW
            }
            Step.PREVIEW -> Unit
        }
    }

    fun back() {
        step = when (step) {
            Step.WORKSPACES, Step.SETTINGS -> Step.WORKSPACES
            Step.PREVIEW -> Step.SETTINGS
        }
        generationError = null
    }

    /** The full config the generator splits: every built-in default, plus the asked values. */
    private fun model(): ObjectNode {
        val workspaces = ConfigJson.mapper.createArrayNode()
        for (row in checked()) {
            val raw = row.descriptor?.let { DescriptorWorkspace.generate(it, row.name, row.root, answers[row].orEmpty()) }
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

    private fun adapterTargets(): List<AdapterTarget> = checked().mapNotNull { row ->
        row.descriptor?.let { AdapterTarget(projectRoot.resolve(row.root), it) }
    }

    /**
     * Writes everything the preview showed: the adapters (an edited copy is left for a manual merge),
     * both config files and the `.gitignore` entry. Only valid on the preview step.
     */
    fun finish(): Finished {
        val config = generated
        check(canFinish() && config != null) { "finish is only valid on the preview step" }
        val merges = mutableListOf<ManualMerge>()
        val written = mutableListOf<Path>()
        for (target in adapterTargets().distinctBy { it.workspaceRoot to it.descriptor.adapter }) {
            when (val result = AdapterExtraction.extract(target.workspaceRoot, target.descriptor, target.contents)) {
                is ExtractionResult.Extracted -> written.add(result.dir)
                is ExtractionResult.ManualMerge -> merges += ManualMerge(target.descriptor.adapter, result.dir, result.reason)
            }
        }
        written.add(write(projectRoot.resolve(ConfigFiles.COMMITTED), RegenerateDiff.render(config.committed)))
        written.add(write(projectRoot.resolve(ConfigFiles.LOCAL), RegenerateDiff.render(config.local)))
        val gitignore = projectRoot.resolve(".gitignore")
        GitIgnoreEntry.apply(if (Files.isRegularFile(gitignore)) Files.readString(gitignore) else null)
            ?.let { written.add(write(gitignore, it)) }
        val chosen = checked()
        return Finished(written, merges, chosen.any { it.descriptor == null }, chosen.map { FinishedWorkspace(it.name, it.descriptor) })
    }

    private fun write(file: Path, text: String): Path = Files.writeString(file, text)
}
