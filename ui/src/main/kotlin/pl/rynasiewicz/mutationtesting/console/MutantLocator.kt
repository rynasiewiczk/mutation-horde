package pl.rynasiewicz.mutationtesting.console

import com.intellij.execution.Location
import com.intellij.execution.PsiLocation
import com.intellij.openapi.application.ReadAction
import com.intellij.execution.testframework.sm.runner.SMTestLocator
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import pl.rynasiewicz.mutationtesting.report.ReportPaths

/**
 * Opens a `mutant://` node at its file, line and column. The file key is placed in the workspace by
 * [ReportPaths] (`adapter.reportRoot` rebasing), and the position is an offset in the document, so no
 * source is parsed. A missing file or a line outside it navigates nowhere.
 */
class MutantLocator(private val paths: ReportPaths) : SMTestLocator {
    override fun getLocation(protocol: String, path: String, project: Project, scope: GlobalSearchScope): List<Location<*>> {
        if (protocol != MutantUrl.PROTOCOL) return emptyList()
        val target = target(path) ?: return emptyList()
        // A language without frontend PSI (C# in Rider) has no file element: the folder stands in as the
        // location's element, and navigation still opens the file at the offset.
        val psiManager = PsiManager.getInstance(project)
        val element: PsiElement = psiManager.findFile(target.file)
            ?: target.file.parent?.let(psiManager::findDirectory)
            ?: return emptyList()
        val offset = target.offset ?: return listOf(PsiLocation(element))
        return listOf(OffsetLocation(project, element.containingFile?.findElementAt(offset) ?: element, target.file, offset))
    }

    /** The file and offset a `mutant://` path names, without PSI; null when the file is gone or the line is outside it. */
    fun target(path: String): Target? {
        val url = MutantUrl.parse(path)
        val file = runCatching { paths.resolve(url.file) }.getOrNull() ?: return null
        val vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)?.takeIf { it.isValid && !it.isDirectory } ?: return null
        val line = url.line ?: return Target(vf, null)
        // Document access needs a read action; the Explorer calls this on the EDT, where Rider's strict check throws without one.
        return ReadAction.compute<Target?, RuntimeException> {
            val document = FileDocumentManager.getInstance().getDocument(vf) ?: return@compute null
            if (line < 1 || line > document.lineCount) return@compute null
            val start = document.getLineStartOffset(line - 1)
            Target(vf, (start + (url.column ?: 1) - 1).coerceIn(start, document.getLineEndOffset(line - 1)))
        }
    }

    /** [offset] is null for a path with no position. */
    class Target(val file: VirtualFile, val offset: Int?)

    /** Navigates to the exact offset, not to the start of the element that holds it. */
    class OffsetLocation(private val project: Project, element: PsiElement, private val vf: VirtualFile, val offset: Int) :
        PsiLocation<PsiElement>(project, element) {
        override fun getOpenFileDescriptor(): OpenFileDescriptor = OpenFileDescriptor(project, vf, offset)
    }
}
