package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.JsonNode
import pl.rynasiewicz.mutationtesting.config.ConfigError
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.config.Variables
import java.nio.file.Path

/**
 * The one reading of `${...}` text in an [AdapterDescriptor], for [workspaceRoot] and the wizard's [answers].
 * `$${` is the escape for a literal `${`.
 */
class DescriptorTemplate(
    private val descriptor: AdapterDescriptor,
    private val workspaceRoot: Path,
    private val answers: Map<String, String> = emptyMap(),
) {
    /**
     * With [keepEscapes] false (a hint, path or argv the wizard runs): `${workspaceRoot}` and `${adapterDir}`
     * expand to absolute paths and `$${` becomes a literal `${`. With [keepEscapes] true (the workspace written
     * to the config): `${adapterDir}` becomes the run-time reference, `${answer:<id>}` expands (a missing answer
     * throws), `${workspaceRoot}` and `$${` stay for the controller. Any other reference is left as written.
     */
    fun text(s: String, keepEscapes: Boolean = false): String = REFERENCE.replace(s) { m ->
        val key = m.groupValues[1]
        when {
            m.value == ESCAPE -> if (keepEscapes) m.value else LITERAL
            keepEscapes && key == AdapterDescriptors.ADAPTER_DIR -> DescriptorWorkspace.adapterDirReference(descriptor.adapter)
            keepEscapes && key.startsWith(AdapterDescriptors.ANSWER_PREFIX) -> {
                val id = key.removePrefix(AdapterDescriptors.ANSWER_PREFIX)
                answers[id] ?: throw IllegalArgumentException("No answer for $id")
            }
            keepEscapes -> m.value
            key == "workspaceRoot" -> workspaceRoot.toString()
            key == AdapterDescriptors.ADAPTER_DIR -> workspaceRoot.resolve(DescriptorWorkspace.adapterDir(descriptor.adapter)).toString()
            else -> m.value
        }
    }

    /** [command] for [os] with its references expanded as an argv the wizard runs. */
    fun argv(command: List<String>, windowsExecutable: String?, os: Os): List<String> =
        executable(command, windowsExecutable, os).map { text(it) }

    companion object {
        private const val ESCAPE = "\$\${"
        private const val LITERAL = "\${"
        private val REFERENCE = Regex("""\$\$\{|\$\{([^}]*)}""")

        /** [command] with its program replaced by [windowsExecutable] on Windows; unchanged elsewhere. */
        fun executable(command: List<String>, windowsExecutable: String?, os: Os): List<String> =
            if (os == Os.WINDOWS && windowsExecutable != null && command.isNotEmpty()) listOf(windowsExecutable) + command.drop(1) else command

        /** Each reference in [tree]'s text that is neither a run-time variable, `${adapterDir}`, `${env:...}` nor an answer in [answerIds]. */
        fun unknownVariables(tree: JsonNode, pointer: String, answerIds: Set<String>): List<ConfigError> = when {
            tree.isTextual -> REFERENCE.findAll(tree.asText()).filter { it.value != ESCAPE }.map { it.groupValues[1] }
                .filterNot { known(it, answerIds) }
                .map { ConfigError(pointer, "Unknown variable \${$it}") }
                .toList()
            tree.isObject -> tree.properties().flatMap { (key, value) -> unknownVariables(value, "$pointer/$key", answerIds) }
            tree.isArray -> tree.flatMapIndexed { i, value -> unknownVariables(value, "$pointer/$i", answerIds) }
            else -> emptyList()
        }

        private fun known(name: String, answerIds: Set<String>): Boolean =
            name in Variables.KNOWN || name == AdapterDescriptors.ADAPTER_DIR || name.startsWith("env:") ||
                (name.startsWith(AdapterDescriptors.ANSWER_PREFIX) && name.removePrefix(AdapterDescriptors.ANSWER_PREFIX) in answerIds)
    }
}
