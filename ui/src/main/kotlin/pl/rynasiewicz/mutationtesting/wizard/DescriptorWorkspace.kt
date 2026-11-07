package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** Turns a descriptor's workspace template into one workspace entry of a config file. */
object DescriptorWorkspace {
    /** Where an adapter is extracted, relative to its workspace root. */
    fun adapterDir(adapter: String) = ".mutation/adapters/$adapter"

    /**
     * What `${adapterDir}` becomes in a generated workspace: the extracted adapter under
     * `${workspaceRoot}`, so the committed file stays relative while the controller runs an absolute
     * path (an argv[0] relative to the process cwd would not resolve against the workspace root).
     */
    fun adapterDirReference(adapter: String) = "\${workspaceRoot}/${adapterDir(adapter)}"

    /** Each question's prefill: [Question.defaultFrom] read under [workspaceRoot], else [Question.default]. */
    fun defaultAnswers(descriptor: AdapterDescriptor, workspaceRoot: Path): Map<String, String> =
        descriptor.questions.mapNotNull { question ->
            val fromFile = question.defaultFrom?.let { readDefault(workspaceRoot.resolve(it.file), it.pattern) }
            (fromFile ?: question.default)?.let { question.id to it }
        }.toMap()

    private fun readDefault(file: Path, pattern: String): String? = try {
        Regex(pattern).find(Files.readString(file))?.groupValues?.getOrNull(1)?.takeIf { it.isNotEmpty() }
    } catch (e: IOException) {
        null
    }

    /**
     * The workspace with [name] and [root], `${adapterDir}` and `${answer:<id>}` expanded; the run-time
     * variables stay for the controller. Throws when the template uses an answer missing from [answers].
     */
    fun generate(descriptor: AdapterDescriptor, name: String, root: String, answers: Map<String, String>): ObjectNode {
        val values = answers.mapKeys { (id, _) -> AdapterDescriptors.ANSWER_PREFIX + id } +
            (AdapterDescriptors.ADAPTER_DIR to adapterDirReference(descriptor.adapter))
        val workspace = descriptor.workspace.deepCopy()
        val entry = workspace.objectNode().put("name", name).put("root", root)
        entry.setAll<JsonNode>(expand(workspace, values) as ObjectNode)
        return entry
    }

    private val reference = Regex("""(?<!\$)\$\{((?:${AdapterDescriptors.ADAPTER_DIR}|${AdapterDescriptors.ANSWER_PREFIX}[^}]*))}""")

    private fun expand(node: JsonNode, values: Map<String, String>): JsonNode = when (node) {
        is TextNode -> TextNode(
            reference.replace(node.asText()) { match ->
                val key = match.groupValues[1]
                values[key] ?: throw IllegalArgumentException("No answer for ${key.removePrefix(AdapterDescriptors.ANSWER_PREFIX)}")
            },
        )
        is ObjectNode -> node.objectNode().also { out -> node.properties().forEach { (k, v) -> out.set<JsonNode>(k, expand(v, values)) } }
        is ArrayNode -> node.arrayNode().also { out -> node.forEach { out.add(expand(it, values)) } }
        else -> node
    }
}
