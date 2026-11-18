package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode
import pl.rynasiewicz.mutationtesting.discovery.Glob
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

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

    /**
     * Each question's prefill: [Question.defaultFrom] read under [workspaceRoot], else [Question.default];
     * a [Question.askOnlyIfFound] question whose file gives nothing is answered with an empty string.
     */
    fun defaultAnswers(descriptor: AdapterDescriptor, workspaceRoot: Path): Map<String, String> =
        descriptor.questions.mapNotNull { question ->
            val fromFile = question.defaultFrom?.let { readDefault(workspaceRoot, it) }
            val answer = fromFile ?: question.default ?: if (question.askOnlyIfFound) "" else null
            answer?.let { question.id to it }
        }.toMap()

    /** The questions the wizard shows: all but an [Question.askOnlyIfFound] one whose file gives nothing. */
    fun askedQuestions(descriptor: AdapterDescriptor, workspaceRoot: Path): List<Question> =
        descriptor.questions.filter { q -> !q.askOnlyIfFound || q.defaultFrom?.let { readDefault(workspaceRoot, it) } != null }

    private fun readDefault(workspaceRoot: Path, from: DefaultFrom): String? {
        val files = if (from.file.any { it in GLOB_CHARS }) matching(workspaceRoot, from.file) else listOf(workspaceRoot.resolve(from.file))
        val pattern = Regex(from.pattern)
        return files.firstNotNullOfOrNull { file ->
            try {
                pattern.find(Files.readString(file))?.groupValues?.getOrNull(1)?.takeIf { it.isNotEmpty() }
            } catch (e: IOException) {
                null
            }
        }
    }

    private val GLOB_CHARS = setOf('*', '?', '[', '{')

    /** Regular files under [root] matching [glob], in path order; hidden folders (`.git`, `.mutation`) are not entered. */
    private fun matching(root: Path, glob: String): List<Path> {
        val found = mutableListOf<Path>()
        Files.walkFileTree(
            root,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val relative = root.relativize(dir).toString().replace('\\', '/')
                    val hidden = dir != root && dir.fileName.toString().startsWith(".")
                    return if (hidden || !Glob.couldMatchBelow(glob, relative)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile && Glob.matches(glob, root.relativize(file).toString().replace('\\', '/'))) found.add(file)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
            },
        )
        return found.sortedBy { root.relativize(it).toString().replace('\\', '/') }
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
