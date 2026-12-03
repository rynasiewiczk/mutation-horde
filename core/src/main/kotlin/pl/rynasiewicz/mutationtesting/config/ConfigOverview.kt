package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.JsonNode
import java.nio.file.Path

/** What the read-only settings page shows: every merged value with its source, or the errors. */
sealed interface ConfigOverview {
    data class Values(val rows: List<Row>) : ConfigOverview

    data class Errors(val errors: List<LocatedError>) : ConfigOverview

    /** One leaf of the merged config; an array of scalars, such as an argv, is one leaf. */
    data class Row(
        val pointer: String,
        /** The value as JSON text, never expanded. */
        val value: String,
        val source: LayerSource?,
        val location: FileLocation?,
        /** Set when the value sits under an adapter's `windows` or `unix` override. */
        val osOverride: Os?,
    ) {
        val sourceLabel: String
            get() = when (source) {
                LayerSource.DEFAULTS -> "built-in default"
                LayerSource.RUN_CONFIGURATION -> "run configuration"
                LayerSource.DIALOG -> "run dialog"
                LayerSource.COMMITTED, LayerSource.LOCAL ->
                    location?.let { "${it.file.fileName}:${it.line}" } ?: source.name
                null -> ""
            }
    }

    companion object {
        /**
         * The grouped page for [result]. Errors keep [previous]'s values when it has any; with none,
         * the page is an empty state naming the file to fix.
         */
        fun model(result: LoadResult, previous: OverviewModel?, projectRoot: Path?): OverviewModel =
            when (val overview = of(result)) {
                is Values -> OverviewModel.of(overview.rows, projectRoot)
                is Errors -> if (isNoConfig(overview.errors)) {
                    OverviewModel.EMPTY.copy(noConfig = true, emptyState = "No mutation config found. Run the setup wizard to create one.")
                } else {
                    val kept = previous?.takeIf { it.workspaces.isNotEmpty() || it.global.isNotEmpty() }
                    val emptyState = if (kept == null) {
                        val file = overview.errors.firstNotNullOfOrNull { it.location?.file?.fileName?.toString() } ?: ConfigFiles.COMMITTED
                        "No settings to show. Fix $file first."
                    } else {
                        null
                    }
                    (kept ?: OverviewModel.EMPTY).copy(errors = overview.errors, emptyState = emptyState)
                }
            }

        private fun isNoConfig(errors: List<LocatedError>) =
            errors.size == 1 && errors[0].location == null && errors[0].message.startsWith(ConfigLoader.NO_CONFIG)

        fun of(result: LoadResult): ConfigOverview {
            val merged = result.merged
            val sources = result.sources
            if (result.errors.isNotEmpty() || merged == null || sources == null) return Errors(result.errors)
            val rows = mutableListOf<Row>()
            fun visit(node: JsonNode, pointer: String) {
                if (node.isObject) {
                    for ((key, value) in node.properties()) visit(value, "$pointer/$key")
                } else if (node.isArray && node.any { it.isContainerNode }) {
                    node.forEachIndexed { i, value -> visit(value, "$pointer/$i") }
                } else {
                    val origin = sources.origin(pointer)
                    rows += Row(pointer, ConfigJson.mapper.writeValueAsString(node), origin?.source, origin?.location, osOverrideOf(pointer))
                }
            }
            visit(merged, "")
            return Values(rows)
        }

        fun needsReload(changedFileNames: List<String>): Boolean =
            changedFileNames.any { ConfigFiles.isConfigFile(it.substringAfterLast('/')) }

        private fun osOverrideOf(pointer: String): Os? = when {
            "/adapter/windows/" in pointer -> Os.WINDOWS
            "/adapter/unix/" in pointer -> Os.LINUX
            else -> null
        }
    }
}

/** A row with its catalogue entry; [label] is null for a key the catalogue does not know. */
data class DisplayRow(val row: ConfigOverview.Row, val label: ConfigLabel?)

data class GroupSection(val group: ConfigGroup, val rows: List<DisplayRow>)

/** The adapter capability a Run defaults field needs, by field. */
val RUN_DEFAULT_CAPABILITIES: Map<LocalOverridesWriter.Field, Capability> = mapOf(
    LocalOverridesWriter.Field.TIMEOUT to Capability.MUTANT_TIMEOUT,
    LocalOverridesWriter.Field.JOBS to Capability.PARALLEL_JOBS,
    LocalOverridesWriter.Field.SAMPLE to Capability.SAMPLE,
)

/** [name] is null for a workspace without one, which cannot be overridden locally. */
data class WorkspaceSection(val title: String, val groups: List<GroupSection>, val name: String? = null, val declared: Set<String> = RUN_DEFAULT_CAPABILITIES.values.map(Capability::wireName).toSet())

/** The settings page as data: per-workspace groups, global groups, the raw rows and any errors. */
data class OverviewModel(
    val workspaces: List<WorkspaceSection>,
    val global: List<GroupSection>,
    val rawRows: List<ConfigOverview.Row>,
    val errors: List<LocatedError> = emptyList(),
    /** Set only when there are no values to show. */
    val emptyState: String? = null,
    /** The project has no config file yet; that is a setup state, not an error. */
    val noConfig: Boolean = false,
) {
    companion object {
        val EMPTY = OverviewModel(emptyList(), emptyList(), emptyList())

        private val workspacePointer = Regex("^/workspaces/(\\d+)(/.*)$")

        fun of(rows: List<ConfigOverview.Row>, projectRoot: Path?): OverviewModel {
            val byWorkspace = rows.filter { workspacePointer.matches(it.pointer) }
                .groupBy { workspacePointer.matchEntire(it.pointer)!!.groupValues[1].toInt() }
            val workspaces = byWorkspace.toSortedMap().map { (index, workspaceRows) ->
                fun text(key: String) = workspaceRows.firstOrNull { it.pointer == "/workspaces/$index/$key" }
                    ?.let { ConfigJson.read(it.value).asText() }
                val capabilities = workspaceRows.firstOrNull { it.pointer == "/workspaces/$index/adapter/capabilities" }
                    ?.let { ConfigJson.read(it.value).map(JsonNode::asText) }.orEmpty()
                // A setting the adapter does not honour is not shown as if it did something.
                val shown = workspaceRows.filterNot { it.pointer == "/workspaces/$index/baselineRuns" && Capability.BASELINE_RUNS.wireName !in capabilities }
                WorkspaceSection(title(text("name") ?: "Workspace ${index + 1}", text("root"), projectRoot), groups(shown), text("name"), capabilities.toSet())
            }
            return OverviewModel(workspaces, groups(rows.filterNot { workspacePointer.matches(it.pointer) }), rows)
        }

        private fun title(name: String, root: String?, projectRoot: Path?): String =
            if (root == null) name else "$name (${relative(root, projectRoot)})"

        private fun relative(root: String, projectRoot: Path?): String {
            val path = runCatching { Path.of(root) }.getOrNull() ?: return root
            if (projectRoot == null || !path.isAbsolute) return root
            val base = projectRoot.toAbsolutePath().normalize()
            val absolute = path.normalize()
            return if (absolute.startsWith(base) && absolute != base) base.relativize(absolute).toString().replace('\\', '/') else root
        }

        private fun groups(rows: List<ConfigOverview.Row>): List<GroupSection> {
            val display = rows.map { DisplayRow(it, ConfigLabels.forPointer(it.pointer)) }
            return display.groupBy { it.label?.group ?: ConfigGroup.ADVANCED }
                .toSortedMap()
                .map { (group, members) -> GroupSection(group, members.sortedBy { it.label?.order ?: Int.MAX_VALUE }) }
        }
    }
}
