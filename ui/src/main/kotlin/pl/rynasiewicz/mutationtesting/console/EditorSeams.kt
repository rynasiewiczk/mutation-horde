package pl.rynasiewicz.mutationtesting.console

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentManagerListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import pl.rynasiewicz.mutationtesting.controller.EditorLock
import java.nio.file.Path

/** Makes the target files' documents read-only for a run, so the editor cannot change what the adapter mutates. */
class DocumentEditorLock : EditorLock {
    override fun lock(files: List<Path>) = setReadOnly(files, true)

    override fun unlock(files: List<Path>) = setReadOnly(files, false)

    private fun setReadOnly(files: List<Path>, readOnly: Boolean) = ApplicationManager.getApplication().invokeAndWait {
        for (file in files) {
            val vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file) ?: continue
            FileDocumentManager.getInstance().getDocument(vf)?.setReadOnly(readOnly)
        }
    }
}

/**
 * Hands a save of a target file during a run to [onSave] before the document is written, so the
 * controller keeps it as a backup before its restore can overwrite it. Listens until [parent] is disposed.
 */
class SaveCapture(project: Project, parent: Disposable, files: List<Path>, private val onSave: (Path, ByteArray) -> Unit) :
    FileDocumentManagerListener {
    private val targets = files.map { it.toAbsolutePath().normalize() }.toSet()

    init {
        project.messageBus.connect(parent).subscribe(FileDocumentManagerListener.TOPIC, this)
    }

    override fun beforeDocumentSaving(document: Document) {
        val vf = FileDocumentManager.getInstance().getFile(document) ?: return
        val path = runCatching { vf.toNioPath().toAbsolutePath().normalize() }.getOrNull() ?: return
        if (path !in targets) return
        // The bytes the save will write: the file's own line separator, charset and BOM.
        val text = document.text.replace("\n", vf.detectedLineSeparator ?: "\n")
        onSave(path, (vf.bom ?: ByteArray(0)) + text.toByteArray(vf.charset))
    }
}
