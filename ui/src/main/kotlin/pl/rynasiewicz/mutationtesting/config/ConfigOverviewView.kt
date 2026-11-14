package pl.rynasiewicz.mutationtesting.config

import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.CollapsibleRow
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.table.JBTable
import java.awt.event.ActionEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.AbstractAction
import javax.swing.KeyStroke
import javax.swing.table.DefaultTableModel

/** Remembers which sections the user collapsed; absent means "use the default". */
interface CollapseStore {
    fun get(key: String): Boolean?

    fun set(key: String, expanded: Boolean)
}

/** What the page can ask the IDE to do. Each is a plain callback so the view stays testable. */
class OverviewActions(
    val openFile: (Path) -> Unit,
    val openLocation: (FileLocation) -> Unit,
    val openWizard: () -> Unit,
    /** Called after the view changed a file, so the page can reload. */
    val changed: () -> Unit,
)

/** Creates the local overrides file. It never overwrites one. */
object LocalOverridesFile {
    fun create(projectRoot: Path): Path {
        val file = projectRoot.resolve(ConfigFiles.LOCAL)
        if (!Files.exists(file)) Files.writeString(file, "{}\n")
        return file
    }
}

/**
 * The settings page for one [OverviewModel]: a header with the config files, one collapsible
 * section per workspace, and the raw table under Advanced. Read-only.
 */
class ConfigOverviewView(
    private val model: OverviewModel,
    private val projectRoot: Path?,
    private val actions: OverviewActions,
    private val store: CollapseStore,
) {
    val workspaceSections = mutableListOf<CollapsibleRow>()
    lateinit var advanced: CollapsibleRow
        private set
    val rawTable: JBTable
    val component: DialogPanel

    private val rawLocations = model.rawRows.map { it.location }
    private val rawModel = object : DefaultTableModel() {
        override fun isCellEditable(row: Int, column: Int) = false
    }

    init {
        rawModel.setDataVector(
            model.rawRows.map { row ->
                arrayOf<Any>(row.pointer, row.value, listOfNotNull(row.sourceLabel, ConfigDisplay.osNote(row.osOverride)?.let { "($it)" }).joinToString(" "))
            }.toTypedArray(),
            arrayOf<Any>("Key", "Value", "Source"),
        )
        rawTable = JBTable(rawModel).also(::wireNavigation)
        component = panel {
            header()
            model.emptyState?.let { row { label(it) } }
            model.errors.forEach { error -> row { label(describe(error)) } }
            model.workspaces.forEachIndexed { index, workspace -> workspaceSection(index, workspace) }
            if (model.global.isNotEmpty()) model.global.forEach { groupSection(it) }
            advancedSection()
        }
    }

    private fun Panel.header() {
        row {
            if (projectRoot != null) {
                fileLink(ConfigFiles.COMMITTED) { actions.openFile(projectRoot.resolve(ConfigFiles.COMMITTED)) }
                val local = projectRoot.resolve(ConfigFiles.LOCAL)
                if (Files.isRegularFile(local)) {
                    fileLink(ConfigFiles.LOCAL) { actions.openFile(local) }
                } else {
                    fileLink(CREATE_LOCAL) {
                        actions.openFile(LocalOverridesFile.create(projectRoot))
                        actions.changed()
                    }
                }
            }
            fileLink(RUN_WIZARD) { actions.openWizard() }
        }
    }


    private fun Row.fileLink(text: String, perform: () -> Unit) {
        cell(ActionLink(text) { perform() })
    }

    private fun Panel.workspaceSection(index: Int, workspace: WorkspaceSection) {
        val key = "workspace.${workspace.title}"
        val section = collapsibleGroup(workspace.title) {
            workspace.groups.forEach { groupSection(it) }
        }
        section.expanded = initiallyExpanded(index, store.get(key))
        section.addExpandedListener { store.set(key, it) }
        workspaceSections += section
    }

    private fun Panel.groupSection(section: GroupSection) {
        val rows = section.rows.filter { it.label != null }
        if (rows.isEmpty()) return
        group(section.group.title) {
            rows.forEach { display ->
                val label = display.label!!
                val value = ConfigDisplay.format(display.row.pointer, display.row.value, label.unit).text
                val os = ConfigDisplay.osNote(display.row.osOverride)?.let { " ($it)" }.orEmpty()
                row("${label.label}:") { cell(JBLabel(value + os)) }
            }
        }
    }

    private fun Panel.advancedSection() {
        advanced = collapsibleGroup("Advanced") {
            row { cell(JBScrollPane(rawTable)).align(AlignX.FILL) }
        }
        advanced.expanded = false
    }

    private fun describe(error: LocatedError): String {
        val where = error.location?.let { "${it.file.fileName}:${it.line}:${it.column}: " }.orEmpty()
        return where + error.message
    }

    private fun wireNavigation(table: JBTable) {
        table.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2) openSelected(table)
            }
        })
        table.inputMap.put(KeyStroke.getKeyStroke("ENTER"), OPEN)
        table.actionMap.put(OPEN, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) = openSelected(table)
        })
    }

    private fun openSelected(table: JBTable) {
        rawLocations.getOrNull(table.selectedRow)?.let(actions.openLocation)
    }

    companion object {
        const val CREATE_LOCAL = "Create local overrides"
        const val RUN_WIZARD = "Run setup wizard…"
        const val OPEN = "mutation.openSource"

        /** The first workspace starts open; a stored choice wins. */
        fun initiallyExpanded(index: Int, stored: Boolean?): Boolean = stored ?: (index == 0)
    }
}
