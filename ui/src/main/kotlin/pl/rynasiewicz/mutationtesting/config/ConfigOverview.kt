package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.JsonNode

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
