package pl.rynasiewicz.mutationtesting.decoration

import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.projectView.ProjectViewNode
import com.intellij.ide.projectView.ProjectViewNodeDecorator
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.Key
import com.intellij.openapi.editor.colors.CodeInsightColors
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.ui.SimpleTextAttributes
import com.intellij.util.concurrency.AppExecutorUtil
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.Thresholds
import pl.rynasiewicz.mutationtesting.config.isTrustedForMutationRuns
import pl.rynasiewicz.mutationtesting.console.RunStoredListener
import pl.rynasiewicz.mutationtesting.controller.Watch
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import pl.rynasiewicz.mutationtesting.discovery.Ownership
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.RunHistory
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.ScoreLabel
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.asRunHistory
import java.nio.file.Path

/** One configured workspace as the decorations read it. */
class DecoratedWorkspace(
    val root: Path,
    val reportRoot: String?,
    val thresholds: Thresholds,
    val history: RunHistory,
    /** Whether the workspace claims a workspace-relative file path as a source or test. */
    val owns: (String) -> Boolean = { true },
)

/**
 * The configured workspaces, loaded once and dropped when a run is stored. A file belongs to the
 * workspace with the deepest root holding it whose globs claim it (a folder, or a file none claims,
 * to the deepest root); a file in no workspace, an invalid config and an
 * untrusted project decorate nothing.
 */
class Decorations(private val projectRoot: () -> Path?, private val trusted: () -> Boolean) {
    @Volatile
    private var cached: List<DecoratedWorkspace>? = null

    fun invalidate() {
        cached = null
    }

    private fun workspaces(): List<DecoratedWorkspace> = cached ?: load().also { cached = it }

    private fun load(): List<DecoratedWorkspace> {
        val root = projectRoot() ?: return emptyList()
        if (!trusted()) return emptyList()
        val config = ConfigLoader.load(root, emptyList()).config ?: return emptyList()
        return config.workspaces.orEmpty().map { workspace ->
            val wsRoot = RunRequest.workspaceRoot(root, workspace)
            val history = HistoryStore(wsRoot.resolve(workspace.storage!!.reports!!), workspace.name!!, workspace.storage!!).asRunHistory()
            DecoratedWorkspace(wsRoot, workspace.adapter?.reportRoot, workspace.results!!.thresholds!!, history) { DefaultDiscovery.owns(workspace, it) }
        }
    }

    private fun locate(file: VirtualFile): Pair<DecoratedWorkspace, String>? {
        val path = runCatching { file.toNioPath() }.getOrNull() ?: return null
        val enclosing = workspaces().mapNotNull { ws -> ReportKeys.workspacePath(path, ws.root)?.let { ws to it } }
        return Ownership.owner(enclosing, { it.first.root.nameCount }) { (ws, rel) -> file.isDirectory || ws.owns(rel) }
    }

    fun score(file: VirtualFile): ScoreLabel? {
        val (ws, path) = locate(file) ?: return null
        return FolderScores.label(path, ws.history, ws.reportRoot, ws.thresholds)
    }

    fun highlights(file: VirtualFile, text: CharSequence, bytes: ByteArray): List<Highlight> {
        if (file.isDirectory) return emptyList()
        val (ws, path) = locate(file) ?: return emptyList()
        return SurvivorHighlights.of(path, text, Watch.hash(bytes), ws.history, ws.reportRoot)
    }
}

@Service(Service.Level.PROJECT)
class ProjectDecorations(project: Project) {
    val decorations = Decorations({ project.basePath?.let(Path::of) }, { project.isTrustedForMutationRuns() })
}

/** A file's or folder's score from the newest stored run, beside its name in the Project view. */
class MutationScoreDecorator(private val decorations: ((Project) -> Decorations) = { it.service<ProjectDecorations>().decorations }) :
    ProjectViewNodeDecorator {
    override fun decorate(node: ProjectViewNode<*>, data: PresentationData) {
        val project = node.project ?: return
        val file = node.virtualFile ?: return
        val label = decorations(project).score(file) ?: return
        if (data.coloredText.isEmpty()) data.addText(data.presentableText, SimpleTextAttributes.REGULAR_ATTRIBUTES)
        data.addText("  " + label.text, SimpleTextAttributes.GRAYED_ATTRIBUTES)
    }
}

/**
 * Paints survivor highlights into open documents, and repaints them when a file opens, a file
 * open in an editor changes on disk (a save included), or a run is stored. A document with unsaved
 * edits is left unpainted.
 */
class SurvivorHighlighter(
    private val project: Project,
    parent: Disposable,
    private val decorations: () -> Decorations = { project.service<ProjectDecorations>().decorations },
) {
    init {
        val bus = project.messageBus.connect(parent)
        bus.subscribe(RunStoredListener.TOPIC, RunStoredListener { decorations().invalidate(); repaintAll() })
        bus.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
            override fun fileOpened(source: FileEditorManager, file: VirtualFile) = paint(file)
        })
        bus.subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                // Only open files are repainted: a mass change must not load documents or hash files.
                val editors = FileEditorManager.getInstance(project)
                events.mapNotNull { it.file }.distinct().filter(editors::isFileOpen).forEach(::paint)
            }
        })
    }

    fun repaintAll() = FileEditorManager.getInstance(project).openFiles.forEach(::paint)

    private class Computed(val document: Document, val stamp: Long, val highlights: List<Highlight>)

    /** Hashes the file and maps its ranges in a background read action, then applies them on the EDT. */
    fun paint(file: VirtualFile) {
        ReadAction.nonBlocking<Computed?> {
            val document = FileDocumentManager.getInstance().getDocument(file) ?: return@nonBlocking null
            // Unsaved edits: the disk hash still matches while offsets would map onto the edited text.
            val highlights = if (FileDocumentManager.getInstance().isDocumentUnsaved(document)) {
                emptyList()
            } else {
                decorations().highlights(file, document.immutableCharSequence, file.contentsToByteArray())
            }
            Computed(document, document.modificationStamp, highlights)
        }
            .expireWith(project)
            .finishOnUiThread(ModalityState.any()) { computed -> computed?.let(::apply) }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    private fun apply(computed: Computed) {
        val document = computed.document
        // Edited since the ranges were computed: they no longer fit, so the current paint stays.
        if (document.modificationStamp != computed.stamp) return
        val markup = DocumentMarkupModel.forDocument(document, project, true)
        document.getUserData(PAINTED)?.forEach(markup::removeHighlighter)
        document.putUserData(PAINTED, computed.highlights.map { h ->
            val key = if (h.kind == HighlightKind.SURVIVED) CodeInsightColors.WARNINGS_ATTRIBUTES else CodeInsightColors.WEAK_WARNING_ATTRIBUTES
            markup.addRangeHighlighter(key, h.range.first, h.range.last + 1, HighlighterLayer.WARNING, HighlighterTargetArea.EXACT_RANGE)
                .also { it.errorStripeTooltip = h.tooltip }
        })
    }

    companion object {
        /** The highlighters painted on a document, kept on the document so a closed one is collectable. */
        val PAINTED: Key<List<RangeHighlighter>> = Key.create("mutation.survivorHighlighters")
    }
}

class SurvivorHighlighterStartup : ProjectActivity {
    override suspend fun execute(project: Project) {
        SurvivorHighlighter(project, project.service<HighlighterLifetime>()).repaintAll()
    }
}

@Service(Service.Level.PROJECT)
class HighlighterLifetime : Disposable {
    override fun dispose() = Unit
}
