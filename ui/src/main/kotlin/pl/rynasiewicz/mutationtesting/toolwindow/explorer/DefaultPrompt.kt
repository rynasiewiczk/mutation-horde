package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import java.nio.file.Path

/** Adds a starter `prompts` template to a workspace of the committed mutation config. */
object DefaultPrompt {
    const val NAME = "default"
    const val AUTO_ADD_BUDGET_MS = 3_000L

    val TEMPLATE = """
        Based on the logs from mutation tests session propose an improvement to the logic or the tests for {target} in order to handle the surviving mutants.
        Make a decision on whether the survivor is an actual bug or rather a gap in the tests. Explain your reasoning and suggestion you're making.
        Do not change anything yet, present your findings and wait for a verdict.

        Related tests:
        {tests}

        Last run: {lastRun}

        Surviving mutants:
        {survivors}
    """.trimIndent()

    /** [text] with [TEMPLATE] under `prompts` of workspace [workspace]; null when that workspace is not in it. */
    fun addTo(text: String, workspace: String?): String? {
        val mapper = ObjectMapper()
        val root = mapper.readTree(text) as? ObjectNode ?: return null
        val target = root.path("workspaces").firstOrNull { it.path("name").asText() == workspace } as? ObjectNode ?: return null
        val prompts = target.get("prompts") as? ObjectNode ?: target.putObject("prompts")
        if (!prompts.has(NAME)) prompts.put(NAME, TEMPLATE)
        return com.intellij.openapi.util.text.StringUtil.convertLineSeparators(mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root)) + "\n"
    }

    /** Why [write] could not add the default, for the user. */
    fun reasonNotFound(workspace: String?) = "Workspace \"$workspace\" is not in ${ConfigFiles.COMMITTED}, so the default cannot be added there."

    /** Writes the default into the committed config; null on success, else the reason it failed. */
    fun write(projectRoot: Path, workspace: String?): String? {
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectRoot.resolve(ConfigFiles.COMMITTED))
            ?: return "${ConfigFiles.COMMITTED} not found in $projectRoot."
        return try {
            val manager = FileDocumentManager.getInstance()
            val current = manager.getDocument(file)?.text ?: String(file.contentsToByteArray(), Charsets.UTF_8)
            val updated = addTo(current, workspace) ?: return reasonNotFound(workspace)
            WriteAction.runAndWait<java.io.IOException> {
                val document = manager.getDocument(file)
                if (document != null) {
                    document.setText(updated)
                    manager.saveDocument(document)
                } else VfsUtil.saveText(file, updated)
            }
            null
        } catch (e: Exception) {
            "Could not update ${ConfigFiles.COMMITTED}: ${e.message ?: e.javaClass.simpleName}"
        }
    }
}
