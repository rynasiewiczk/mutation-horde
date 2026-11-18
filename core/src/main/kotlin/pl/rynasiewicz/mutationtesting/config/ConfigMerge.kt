package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.JsonNodeFactory
import com.fasterxml.jackson.databind.node.ObjectNode

/**
 * Layers, later wins: objects merge deep, an array is replaced whole, an explicit null unsets the key,
 * and workspaces are matched by name; a later layer's workspace with no match is dropped, and
 * ConfigLoader reports it. The built-in defaults are a workspace fragment applied under
 * every workspace.
 */
object ConfigMerge {
    private const val WORKSPACES = "workspaces"
    private const val NAME = "name"

    /** [documents] in layer order: committed file, local file, run configuration, per-run dialog. */
    fun merge(defaults: JsonNode, documents: List<JsonNode>): JsonNode {
        val merged = documents.fold<JsonNode, ObjectNode>(JsonNodeFactory.instance.objectNode()) { acc, layer -> mergeObjects(acc, layer) }
        val workspaces = merged[WORKSPACES] as? ArrayNode ?: return merged
        merged.set<JsonNode>(WORKSPACES, workspaces.map { mergeObjects(defaults.deepCopy(), it) }.toArrayNode())
        return merged
    }

    private fun mergeObjects(base: JsonNode, over: JsonNode): ObjectNode {
        val result = (base as? ObjectNode)?.deepCopy() ?: JsonNodeFactory.instance.objectNode()
        for ((key, value) in over.properties()) {
            val current = result[key]
            when {
                value.isNull -> result.remove(key)
                key == WORKSPACES && current is ArrayNode && value is ArrayNode -> result.set<JsonNode>(key, mergeWorkspaces(current, value))
                current is ObjectNode && value is ObjectNode -> result.set<JsonNode>(key, mergeObjects(current, value))
                else -> result.set<JsonNode>(key, withoutNulls(value))
            }
        }
        return result
    }

    private fun mergeWorkspaces(base: ArrayNode, over: ArrayNode): ArrayNode {
        val merged = base.map { it.deepCopy<JsonNode>() }.toMutableList()
        for (workspace in over) {
            val index = merged.indexOfFirst { it[NAME] != null && it[NAME] == workspace[NAME] }
            if (index >= 0) merged[index] = mergeObjects(merged[index], workspace)
        }
        return merged.toArrayNode()
    }

    /** A key set to null where nothing was set before is still absent. */
    private fun withoutNulls(value: JsonNode): JsonNode =
        if (value is ObjectNode) mergeObjects(JsonNodeFactory.instance.objectNode(), value) else value.deepCopy()

    private fun List<JsonNode>.toArrayNode(): ArrayNode = JsonNodeFactory.instance.arrayNode().addAll(this)
}
