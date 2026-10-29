package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.JsonNode

/** Which layer set a value of the merged config, and where. */
data class ValueOrigin(val source: LayerSource, val layerPointer: String, val location: FileLocation?)

/** For each pointer of the merged config, the last layer that set it. */
class ConfigSources private constructor(private val origins: Map<String, Pair<Int, ValueOrigin>>) {
    /**
     * The origin of [pointer]: the layer that set it, else the latest layer that set something under
     * it, else the origin of its nearest ancestor.
     */
    fun origin(pointer: String): ValueOrigin? {
        origins[pointer]?.let { return it.second }
        origins.filterKeys { it.startsWith("$pointer/") }.values.maxByOrNull { it.first }?.let { return it.second }
        if (pointer.isEmpty()) return null
        return origin(pointer.substringBeforeLast('/'))
    }

    companion object {
        private const val WORKSPACES = "workspaces"

        fun attribute(merged: JsonNode, defaults: ConfigLayer, documents: List<ConfigLayer>): ConfigSources {
            val origins = mutableMapOf<String, Pair<Int, ValueOrigin>>()
            val names = merged.path(WORKSPACES).map { it.path("name").asText(null) }

            fun record(rank: Int, layer: ConfigLayer, node: JsonNode, mergedPointer: String, layerPointer: String) {
                if (node.isNull) {
                    origins.keys.removeIf { it == mergedPointer || it.startsWith("$mergedPointer/") }
                    return
                }
                origins[mergedPointer] = rank to ValueOrigin(layer.source, layerPointer, layer.locate(layerPointer))
                when {
                    node.isObject -> for ((key, value) in node.properties()) {
                        if (mergedPointer.isEmpty() && key == WORKSPACES && value.isArray) {
                            value.forEachIndexed { i, workspace ->
                                val index = names.indexOf(workspace.path("name").asText(null))
                                if (index >= 0) record(rank, layer, workspace, "/$WORKSPACES/$index", "/$WORKSPACES/$i")
                            }
                        } else {
                            record(rank, layer, value, "$mergedPointer/$key", "$layerPointer/$key")
                        }
                    }
                    node.isArray -> node.forEachIndexed { i, value -> record(rank, layer, value, "$mergedPointer/$i", "$layerPointer/$i") }
                }
            }

            names.indices.forEach { index ->
                for ((key, value) in defaults.tree.properties()) record(0, defaults, value, "/$WORKSPACES/$index/$key", "/$key")
            }
            documents.forEachIndexed { i, layer -> record(i + 1, layer, layer.tree, "", "") }
            return ConfigSources(origins)
        }
    }
}
