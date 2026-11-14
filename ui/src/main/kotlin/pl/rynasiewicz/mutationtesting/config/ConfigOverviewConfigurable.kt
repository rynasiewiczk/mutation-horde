package pl.rynasiewicz.mutationtesting.config

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.table.JBTable
import pl.rynasiewicz.mutationtesting.MutationTerms
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.nio.file.Path
import javax.swing.JComponent
import javax.swing.table.DefaultTableModel

/**
 * Settings | Tools | Mutation Explorer: the merged config, read-only, with each value's source.
 * The config files are the only source of truth, so nothing here can be edited.
 */
class ConfigOverviewConfigurable(
    private val load: () -> LoadResult,
    private val project: Project? = null,
) : SearchableConfigurable {
    constructor(project: Project) : this({ ConfigLoader.load(Path.of(project.basePath!!), emptyList()) }, project)

    private var disposable: Disposable? = null
    private var locations: List<FileLocation?> = emptyList()
    private val model = object : DefaultTableModel() {
        override fun isCellEditable(row: Int, column: Int) = false
    }

    override fun getId(): String = MutationTerms.CONFIGURABLE_ID

    override fun getDisplayName(): String = MutationTerms.FEATURE_NAME

    override fun isModified(): Boolean = false

    override fun apply() = Unit

    override fun createComponent(): JComponent {
        val table = JBTable(model)
        table.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount != 2 || project == null) return
                locations.getOrNull(table.selectedRow)?.navigatable(project)?.navigate(true)
            }
        })
        reload()
        val connection = Disposer.newDisposable().also { disposable = it }
        ApplicationManager.getApplication().messageBus.connect(connection).subscribe(
            VirtualFileManager.VFS_CHANGES,
            object : BulkFileListener {
                override fun after(events: List<VFileEvent>) {
                    if (ConfigOverview.needsReload(events.map { it.path })) ApplicationManager.getApplication().invokeLater(::reload)
                }
            },
        )
        return JBScrollPane(table)
    }

    override fun disposeUIResources() {
        disposable?.let(Disposer::dispose)
        disposable = null
    }

    private fun reload() {
        when (val overview = ConfigOverview.of(load())) {
            is ConfigOverview.Values -> {
                model.setDataVector(
                    overview.rows.map { arrayOf<Any>(it.pointer, it.value, it.sourceLabel + when (it.osOverride) {
                        null -> ""
                        Os.WINDOWS -> " (Windows only)"
                        else -> " (macOS and Linux only)"
                    }) }.toTypedArray(),
                    arrayOf<Any>("Key", "Value", "Source (double-click to open)"),
                )
                locations = overview.rows.map { it.location }
            }
            is ConfigOverview.Errors -> {
                model.setDataVector(
                    overview.errors.map { arrayOf<Any>(it.pointer, it.message, it.location?.let { l -> "${l.file.fileName}:${l.line}:${l.column}" } ?: "") }.toTypedArray(),
                    arrayOf<Any>("Error at", "Message", "File (double-click to open)"),
                )
                locations = overview.errors.map { it.location }
            }
        }
    }
}
