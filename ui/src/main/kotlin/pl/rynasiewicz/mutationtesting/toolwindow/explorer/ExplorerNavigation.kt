package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.ide.projectView.ProjectView
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import pl.rynasiewicz.mutationtesting.console.MutantLocator
import pl.rynasiewicz.mutationtesting.console.MutantUrl
import pl.rynasiewicz.mutationtesting.report.ReportPaths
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

    /**
     * Opens a Survivors pane row exactly as double-clicking its mutant node in the Run window does:
     * the same `mutant://` hint through [MutantLocator], caret on line:column. False when the file is
     * gone or the line lies past its end; never throws. Needs no PSI, so it also works for C# in Rider.
     */
    fun openMutant(project: Project, wsRoot: Path, reportRoot: String?, row: SurvivorRow): Boolean {
        val url = SurvivorActions.url(row).toString().removePrefix(MutantUrl.SCHEME)
        val target = runCatching { MutantLocator(ReportPaths(wsRoot, reportRoot)).target(url) }.getOrNull() ?: return false
        val descriptor = OpenFileDescriptor(project, target.file, target.offset ?: 0)
        descriptor.navigate(true)
        return true
    }
}
