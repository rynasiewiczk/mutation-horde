package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.ide.projectView.ProjectView
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import java.nio.file.Path

/** Opens an Explorer entry: a workspace-relative file in the editor, a folder in the Project view. */
object ExplorerNavigation {
    /** False when [path] no longer exists under [wsRoot]. A file opens at the 1-based [line] when given. */
    fun open(project: Project, wsRoot: Path, path: String, line: Int? = null): Boolean {
        val vf = runCatching { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(wsRoot.resolve(path).normalize()) }.getOrNull() ?: return false
        if (vf.isDirectory) ProjectView.getInstance(project).select(null, vf, true)
        else OpenFileDescriptor(project, vf, (line ?: 1) - 1, 0).navigate(true)
        return true
    }
}
