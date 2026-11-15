package pl.rynasiewicz.mutationtesting.config

import com.intellij.icons.AllIcons
import com.intellij.openapi.ui.DialogPanel
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.ExplorerSetup
import javax.swing.SwingConstants
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.CollapsibleRow
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.Row
import com.intellij.ui.dsl.builder.COLUMNS_SHORT
import com.intellij.ui.dsl.builder.columns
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
    /** Shows a long text read-only, under a title. */
    val viewText: (title: String, text: String) -> Unit,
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
    /** Null leaves the page read-only. */
    private val overrides: LocalOverridesIo? = null,
) {
    /** The error banner's text, or null when the config loaded cleanly. */
    var bannerText: String? = null
        private set
    val workspaceSections = mutableListOf<CollapsibleRow>()
    lateinit var advanced: CollapsibleRow
        private set
    val rawTable: JBTable
    val component: DialogPanel

    private class Editable(
        val workspace: String,
        val field: LocalOverridesWriter.Field,
        var original: String,
        val input: JBTextField,
        /** Null when the local file has no key for the field. */
        val resetLink: ActionLink?,
    ) {
        var resetRequested = false

        val modified get() = resetRequested || input.text.trim() != original

        val key get() = "$workspace|${field.key}"
    }

    private val editables = mutableListOf<Editable>()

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
            banner()
            model.emptyState?.let { row { label(it) } }
            model.workspaces.forEachIndexed { index, workspace -> workspaceSection(index, workspace) }
            if (model.global.isNotEmpty()) model.global.forEach { groupSection(it) }
            advancedSection()
        }
    }

    private fun Panel.header() {
        row {
            if (projectRoot != null) {
                val committed = projectRoot.resolve(ConfigFiles.COMMITTED)
                if (Files.isRegularFile(committed)) fileLink(ConfigFiles.COMMITTED) { actions.openFile(committed) }
                val local = projectRoot.resolve(ConfigFiles.LOCAL)
                if (Files.isRegularFile(local)) {
                    fileLink(ConfigFiles.LOCAL) { actions.openFile(local) }
                } else if (!model.noConfig) {
                    fileLink(CREATE_LOCAL) {
                        actions.openFile(LocalOverridesFile.create(projectRoot))
                        actions.changed()
                    }
                }
            }
            fileLink(if (model.noConfig) RUN_WIZARD else RERUN_WIZARD) { actions.openWizard() }
        }
    }


    private fun Panel.banner() {
        val first = model.errors.firstOrNull() ?: return
        val text = "${ExplorerSetup.errorSummary(model.errors.size)}: ${first.message}"
        bannerText = text
        row {
            cell(JBLabel(text, AllIcons.General.Error, SwingConstants.LEFT))
            if (first.location != null) fileLink(GO_TO_FIRST_ERROR) { goToFirstError() }
        }
    }

    /** Opens the first error's file at its line and column. */
    fun goToFirstError() {
        model.errors.firstNotNullOfOrNull { it.location }?.let(actions.openLocation)
    }

    private fun Row.fileLink(text: String, perform: () -> Unit) {
        cell(ActionLink(text) { perform() })
    }

    private fun Panel.workspaceSection(index: Int, workspace: WorkspaceSection) {
        val key = "workspace.${workspace.title}"
        val groups = if (overrides != null && workspace.groups.none { it.group == ConfigGroup.RUN_DEFAULTS }) {
            listOf(GroupSection(ConfigGroup.RUN_DEFAULTS, emptyList())) + workspace.groups
        } else {
            workspace.groups
        }
        val section = collapsibleGroup(workspace.title) {
            groups.forEach { groupSection(it, workspace) }
        }
        section.expanded = initiallyExpanded(index, store.get(key))
        section.addExpandedListener { store.set(key, it) }
        workspaceSections += section
    }

    private fun Panel.groupSection(section: GroupSection, workspace: WorkspaceSection? = null) {
        val editing = overrides != null && workspace != null && section.group == ConfigGroup.RUN_DEFAULTS
        val rows = section.rows.filter { it.label != null }
            .filterNot { editing && it.isRunDefault() && workspace?.name != null }
        if (rows.isEmpty() && !editing) return
        group(section.group.title) {
            if (editing) editableRows(workspace!!, section)
            rows.forEach { display ->
                val label = display.label!!
                val shown = ConfigDisplay.format(display.row.pointer, display.row.value, label.unit)
                val os = ConfigDisplay.osNote(display.row.osOverride)?.let { " ($it)" }.orEmpty()
                row("${label.label}:") {
                    cell(JBLabel(shown.text + os))
                    if (shown.hasMore) fileLink(viewLabel(display.row.pointer)) { actions.viewText(label.label, shown.full) }
                    sourceCell(display.row)
                }
            }
        }
    }

    private fun DisplayRow.isRunDefault() =
        LocalOverridesWriter.Field.entries.any { field -> LocalOverridesWriter.isPointerOf(row.pointer, field) }

    private fun Panel.editableRows(workspace: WorkspaceSection, section: GroupSection) {
        val name = workspace.name
        if (name == null) {
            row { comment(LocalOverridesWriter.NEEDS_NAME) }
            return
        }
        val committed = overrides?.readCommitted().orEmpty()
        val local = overrides?.readLocal()
        if (model.errors.isNotEmpty()) row { comment(FIX_ERRORS) }
        // A field the adapter cannot use is hidden, unless an override is left to reset.
        LocalOverridesWriter.Field.entries.filter { RUN_DEFAULT_CAPABILITIES.getValue(it) in workspace.declared || LocalOverridesWriter.hasOverride(local, name, it) }.forEach { field ->
            val display = section.rows.firstOrNull { LocalOverridesWriter.isPointerOf(it.row.pointer, field) }
            val label = ConfigLabels.forPointer(LocalOverridesWriter.pointerOf(field))!!
            val original = display?.row?.value?.takeIf { it != "null" }?.let { ConfigJson.read(it).asText() }.orEmpty()
            row("${label.label}:") {
                val input = JBTextField(original)
                input.emptyText.text = LocalOverridesWriter.projectValue(committed, name, field)?.let { "$PROJECT_VALUE$it" } ?: NO_PROJECT_VALUE
                val link = ActionLink(RESET_TO_PROJECT) {}.takeIf { LocalOverridesWriter.hasOverride(local, name, field) }
                val editable = Editable(name, field, original, input, link)
                editables += editable
                cell(input).columns(COLUMNS_SHORT).enabled(model.errors.isEmpty())
                    .comment(label.help)
                    .validationOnInput { box ->
                        box.text.takeIf { it.isNotBlank() }?.let { LocalOverridesWriter.validate(field, it) }?.let { error(it) }
                    }
                label.unit?.takeIf { it !in label.label }?.let { label(it) }
                if (link != null) {
                    link.addActionListener {
                        editable.resetRequested = true
                        input.text = LocalOverridesWriter.projectValue(committed, name, field)?.toString().orEmpty()
                        link.isVisible = false
                    }
                    cell(link).enabled(model.errors.isEmpty())
                }
                display?.let { sourceCell(it.row) }
            }
        }
        row { comment("$BLANK_HINT $PRECEDENCE") }
    }

    /** The unapplied edits, keyed by workspace and field, so a rebuilt page can show them again. */
    fun pendingEdits(): Map<String, String> = editables.filter { it.modified }.associate { it.key to it.input.text }

    /** Puts [edits] from [pendingEdits] back into the fields they belong to. */
    fun restore(edits: Map<String, String>) {
        editables.forEach { e -> edits[e.key]?.let { e.input.text = it } }
    }

    /** True when a Run defaults field was edited or its override was reset. */
    fun isModified(): Boolean = editables.any { it.modified }

    /** Puts every field back to the loaded value. */
    fun reset() {
        editables.forEach {
            it.input.text = it.original
            it.resetRequested = false
            it.resetLink?.isVisible = true
        }
    }

    /** Writes the edited fields to the local overrides file. Returns a message instead when one is invalid. */
    fun apply(): String? {
        val io = overrides ?: return null
        if (model.errors.isNotEmpty()) return FIX_ERRORS
        val changes = editables.filter { it.modified }
            .map { LocalOverridesWriter.Change(it.workspace, it.field, it.input.text.trim().takeIf { text -> text.isNotEmpty() }) }
        if (changes.isEmpty()) return null
        return when (val result = LocalOverridesWriter.applyAll(io.readCommitted().orEmpty(), io.readLocal(), changes)) {
            is LocalOverridesWriter.Result.Invalid -> result.message
            is LocalOverridesWriter.Result.Written -> {
                io.writeLocal(result.text)
                editables.filter { it.modified }.forEach { it.original = it.input.text.trim(); it.resetRequested = false }
                actions.changed()
                null
            }
            LocalOverridesWriter.Result.Unchanged -> null
        }
    }

    private fun viewLabel(pointer: String) = if ("/prompts/" in pointer) VIEW_PROMPT else VIEW

    /** A committed or local value links to its line; any other layer is plain text that explains the order. */
    private fun Row.sourceCell(row: ConfigOverview.Row) {
        val location = row.location
        if ((row.source == LayerSource.COMMITTED || row.source == LayerSource.LOCAL) && location != null) {
            fileLink(row.sourceLabel) { actions.openLocation(location) }
        } else if (row.sourceLabel.isNotEmpty()) {
            cell(JBLabel(row.sourceLabel).apply { toolTipText = "Later sources override earlier ones: $LAYER_ORDER" })
        }
    }

    private fun Panel.advancedSection() {
        advanced = collapsibleGroup("Advanced") {
            row { cell(JBScrollPane(rawTable)).align(AlignX.FILL) }
        }
        advanced.expanded = false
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
        const val GO_TO_FIRST_ERROR = "Go to first error"
        const val VIEW = "View"
        const val VIEW_PROMPT = "View full prompt…"
        const val LAYER_ORDER = "defaults → committed → local → run configuration"
        const val PROJECT_VALUE = "Project value: "
        const val NO_PROJECT_VALUE = "No project value"
        const val BLANK_HINT = "Leave a field empty to use the project value."
        const val FIX_ERRORS = "Fix the configuration errors above to edit these values."
        const val RESET_TO_PROJECT = "Reset to project value"
        const val PRECEDENCE = "A run configuration's own value takes precedence."
        const val CREATE_LOCAL = "Create local overrides"
        const val RUN_WIZARD = "Run setup wizard…"
        const val RERUN_WIZARD = "Re-run setup wizard…"
        const val OPEN = "mutation.openSource"

        /** The first workspace starts open; a stored choice wins. */
        fun initiallyExpanded(index: Int, stored: Boolean?): Boolean = stored ?: (index == 0)
    }
}
