package pl.rynasiewicz.mutationtesting.config

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import pl.rynasiewicz.mutationtesting.MutationTerms
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.ExplorerRerun
import pl.rynasiewicz.mutationtesting.wizard.ui.WizardDialog
import java.awt.BorderLayout
import java.nio.file.Path
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Settings | Tools | Mutation Explorer: the merged config grouped per workspace, with each value's
 * source. Only a workspace's timeout, jobs and sample are editable; they are written to the local
 * overrides file and never to the committed one (ADR 0027).
 */
class ConfigOverviewConfigurable(
    private val load: () -> LoadResult,
    private val project: Project? = null,
) : SearchableConfigurable {
    constructor(project: Project) : this({ ConfigLoader.load(Path.of(project.basePath!!), emptyList()) }, project)

    private var disposable: Disposable? = null
    private var previous: OverviewModel? = null
    private var view: ConfigOverviewView? = null
    private val content = JPanel(BorderLayout())

    private val projectRoot: Path? get() = project?.basePath?.let(Path::of)

    private val store = object : CollapseStore {
        private val properties get() = project?.let { PropertiesComponent.getInstance(it) } ?: PropertiesComponent.getInstance()

        override fun get(key: String): Boolean? = if (properties.isValueSet(PREFIX + key)) properties.getBoolean(PREFIX + key) else null

        override fun set(key: String, expanded: Boolean) = properties.setValue(PREFIX + key, expanded)
    }

    override fun getId(): String = MutationTerms.CONFIGURABLE_ID

    override fun getDisplayName(): String = MutationTerms.FEATURE_NAME

    override fun isModified(): Boolean = view?.isModified() == true

    override fun apply() {
        view?.apply()?.let { throw ConfigurationException(it) }
    }

    override fun reset() {
        view?.reset()
    }

    override fun createComponent(): JComponent {
        reload()
        val connection = Disposer.newDisposable().also { disposable = it }
        ApplicationManager.getApplication().messageBus.connect(connection).subscribe(
            VirtualFileManager.VFS_CHANGES,
            object : BulkFileListener {
                override fun after(events: List<VFileEvent>) {
                    if (ConfigOverview.needsReload(events.map { it.path })) {
                        // Settings is modal, so the default modality would hold the reload until it closes.
                        ApplicationManager.getApplication().invokeLater(::reloadIfLive, ModalityState.any())
                    }
                }
            },
        )
        return content
    }

    override fun disposeUIResources() {
        disposable?.let(Disposer::dispose)
        disposable = null
    }

    /** A queued reload may run after the page is gone; it must not rebuild a component nobody owns. */
    internal fun reloadIfLive() {
        if (disposable != null) reload()
    }

    private fun reload() {
        val pending = view?.pendingEdits().orEmpty()
        val model = ConfigOverview.model(load(), previous, projectRoot).also { previous = it }
        val io = project?.let { p -> projectRoot?.let { DocumentLocalOverridesIo(it, p) } }
        val view = ConfigOverviewView(model, projectRoot, actions(), store, io).also { this.view = it }
        view.restore(pending)
        content.removeAll()
        content.add(JBScrollPane(view.component), BorderLayout.CENTER)
        content.revalidate()
        content.repaint()
    }

    private fun actions() = OverviewActions(
        openFile = { file -> open(FileLocation(file, 1, 1)) },
        openLocation = ::open,
        openWizard = {
            val project = project ?: return@OverviewActions
            val confirmed = ExplorerRerun.confirmAndRun(
                forUpdate = false,
                confirm = { Messages.showYesNoDialog(project, it.message, it.title, Messages.getQuestionIcon()) == Messages.YES },
            ) { WizardDialog.show(project) }
            if (confirmed) reload()
        },
        changed = {
            LocalFileSystem.getInstance().refresh(true)
            reload()
        },
        viewText = { title, text -> showText(title, text) },
    )

    private fun showText(title: String, text: String) {
        object : DialogWrapper(project, true) {
            init {
                this.title = title
                init()
            }

            override fun createCenterPanel(): JComponent =
                JBScrollPane(JBTextArea(text).apply { isEditable = false; lineWrap = true; wrapStyleWord = true })

            override fun createActions() = arrayOf(okAction)
        }.show()
    }

    private fun open(location: FileLocation) {
        val project = project ?: return
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(location.file)
            ?.let { OpenFileDescriptor(project, it, location.line - 1, location.column - 1).navigate(true) }
    }

    private companion object {
        const val PREFIX = "mutation.explorer.settings.collapsed."
    }
}
