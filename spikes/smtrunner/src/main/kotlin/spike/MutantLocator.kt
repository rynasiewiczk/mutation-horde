package spike

import com.intellij.execution.Location
import com.intellij.execution.PsiLocation
import com.intellij.execution.testframework.sm.runner.SMTestLocator
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope

/** `mutant://<project-relative path>[:line:column]`, 1-based. Uses offsets only; never parses source. */
object MutantLocator : SMTestLocator {
    private val pattern = Regex("""^(.*?)(?::(\d+):(\d+))?$""")

    override fun getLocation(protocol: String, path: String, project: Project, scope: GlobalSearchScope): List<Location<*>> {
        if (protocol != "mutant") return emptyList()
        val (file, line, column) = pattern.find(path)?.destructured ?: return emptyList()
        val vf = LocalFileSystem.getInstance().findFileByPath("${project.basePath}/$file") ?: return emptyList()
        val psiFile = PsiManager.getInstance(project).findFile(vf) ?: return emptyList()
        if (line.isEmpty()) return listOf(PsiLocation(psiFile))
        val document = FileDocumentManager.getInstance().getDocument(vf) ?: return listOf(PsiLocation(psiFile))
        val lineIndex = (line.toInt() - 1).coerceIn(0, document.lineCount - 1)
        val offset = document.getLineStartOffset(lineIndex) + column.toInt() - 1
        return listOf(PsiLocation(psiFile.findElementAt(offset) ?: psiFile))
    }
}
