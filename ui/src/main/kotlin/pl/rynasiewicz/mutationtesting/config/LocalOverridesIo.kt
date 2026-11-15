package pl.rynasiewicz.mutationtesting.config

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import java.nio.file.Files
import java.nio.file.Path

/** How the settings page reads the two config files and writes the local one. */
interface LocalOverridesIo {
    fun readCommitted(): String?

    fun readLocal(): String?

    fun writeLocal(text: String)
}

/**
 * Reads through an open document when there is one, so unsaved edits are not lost, and writes
 * through it in a command, so Undo reverts the page's edit.
 */
class DocumentLocalOverridesIo(private val root: Path, private val project: Project) : LocalOverridesIo {
    override fun readCommitted(): String? = read(ConfigFiles.COMMITTED)

    override fun readLocal(): String? = read(ConfigFiles.LOCAL)

    override fun writeLocal(text: String) {
        val file = root.resolve(ConfigFiles.LOCAL)
        val virtual = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)
        if (virtual == null) {
            Files.writeString(file, text)
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)
            return
        }
        val manager = FileDocumentManager.getInstance()
        val document = manager.getDocument(virtual) ?: error("No document for $file")
        WriteCommandAction.runWriteCommandAction(project) { document.setText(text) }
        manager.saveDocument(document)
    }

    private fun read(name: String): String? {
        val virtual = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve(name)) ?: return null
        return FileDocumentManager.getInstance().getCachedDocument(virtual)?.text ?: String(virtual.contentsToByteArray(), Charsets.UTF_8)
    }
}
