package pl.rynasiewicz.mutationtesting.config

import pl.rynasiewicz.mutationtesting.config.LocalOverridesWriter.Field

/**
 * The Run defaults fields of one workspace on the settings page, as data: which fields show, their loaded and
 * project values, what counts as an edit and the one write of the edits. The page only draws it.
 * A field the adapter cannot use is hidden, unless an override is left to reset.
 */
class RunDefaultsForm(private val committed: String, private val local: String?, section: WorkspaceSection) {
    /** One field as loaded: [original] is the effective value as text, [projectValue] the committed one. */
    data class FieldState(
        val field: Field,
        val label: ConfigLabel,
        val original: String,
        val projectValue: Int?,
        val hasOverride: Boolean,
        /** The merged row the field came from, for its source link; null when no layer sets it. */
        val row: DisplayRow?,
    )

    /** What the user did to a field: [text] typed, [reset] when Reset to project value was clicked. */
    data class Edit(val field: Field, val text: String, val reset: Boolean = false)

    val workspace: String? = section.name

    /** True when the workspace has no name, so nothing can be overridden for it. */
    val needsName: Boolean get() = workspace == null

    val fields: List<FieldState> = if (workspace == null) emptyList() else {
        val rows = section.groups.firstOrNull { it.group == ConfigGroup.RUN_DEFAULTS }?.rows.orEmpty()
        Field.entries
            .filter { RUN_DEFAULT_CAPABILITIES.getValue(it).wireName in section.declared || LocalOverridesWriter.hasOverride(local, workspace, it) }
            .map { field ->
                val row = rows.firstOrNull { LocalOverridesWriter.isPointerOf(it.row.pointer, field) }
                FieldState(
                    field,
                    ConfigLabels.forPointer(LocalOverridesWriter.pointerOf(field))!!,
                    row?.row?.value?.takeIf { it != "null" }?.let { ConfigJson.read(it).asText() }.orEmpty(),
                    LocalOverridesWriter.projectValue(committed, workspace, field),
                    LocalOverridesWriter.hasOverride(local, workspace, field),
                    row,
                )
            }
    }

    /** True when [edit] differs from the loaded value or asks for a reset. */
    fun modified(edit: Edit): Boolean = edit.reset || edit.text.trim() != fields.first { it.field == edit.field }.original

    /** The text a field shows after Reset to project value. */
    fun resetText(field: Field): String = LocalOverridesWriter.projectValue(committed, workspace, field)?.toString().orEmpty()

    /** The writes for the modified [edits]; a blank text or a requested reset removes the override. */
    fun changes(edits: List<Edit>): List<LocalOverridesWriter.Change> =
        edits.filter(::modified).map { LocalOverridesWriter.Change(workspace, it.field, it.text.trim().takeIf { text -> text.isNotEmpty() && !it.reset }) }

    /** Writes the modified [edits] to the local text. */
    fun apply(edits: List<Edit>): LocalOverridesWriter.Result {
        val changes = changes(edits)
        return if (changes.isEmpty()) LocalOverridesWriter.Result.Unchanged else LocalOverridesWriter.applyAll(committed, local, changes)
    }
}
