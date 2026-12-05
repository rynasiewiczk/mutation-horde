package pl.rynasiewicz.mutationtesting.console

import com.intellij.execution.testframework.AbstractTestProxy
import com.intellij.execution.testframework.TestTreeView
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.vfs.LocalFileSystem
import pl.rynasiewicz.mutationtesting.report.ReconciledRun
import pl.rynasiewicz.mutationtesting.report.ReportPaths
import java.nio.file.Files

/** A console whose finished run can name the tests behind a mutant. */
interface RelatedTestSource {
    /** The finished run; null while it is still running or when it ended without one. */
    val relatedRun: ReconciledRun?
    val paths: ReportPaths
}

/**
 * "Open Test" in a mutation tree's right-click menu: opens the test that killed or covered the
 * selected finished mutant, at its line when the report has one, with a chooser when there are several.
 */
class OpenRelatedTestAction : DumbAwareAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val source = e.getData(TestTreeView.MODEL_DATA_KEY)?.properties as? RelatedTestSource
        e.presentation.isVisible = source != null
        e.presentation.isEnabled = source != null && tests(source, e.getData(AbstractTestProxy.DATA_KEY)).isNotEmpty()
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val source = e.getData(TestTreeView.MODEL_DATA_KEY)?.properties as? RelatedTestSource ?: return
        val tests = tests(source, e.getData(AbstractTestProxy.DATA_KEY))
        when (tests.size) {
            0 -> Unit
            1 -> open(project, source.paths, tests.single())
            else -> JBPopupFactory.getInstance().createPopupChooserBuilder(tests)
                .setTitle("Open Test")
                .setRenderer(com.intellij.ui.dsl.listCellRenderer.textListCellRenderer { label(it) })
                .setItemChosenCallback { open(project, source.paths, it) }
                .createPopup().showInBestPositionFor(e.dataContext)
        }
    }

    companion object {
        /** The selected node's related tests: a finished leaf of a finished run whose files still exist. */
        fun tests(source: RelatedTestSource, proxy: AbstractTestProxy?): List<RelatedTest> {
            val leaf = proxy as? SMTestProxy ?: return emptyList()
            if (!leaf.isLeaf || leaf.isInProgress) return emptyList()
            val id = leaf.metainfo ?: return emptyList()
            val run = source.relatedRun ?: return emptyList()
            return RelatedTests.of(run, id) { file -> runCatching { Files.isRegularFile(source.paths.resolve(file)) }.getOrDefault(false) }
        }

        fun label(test: RelatedTest): String {
            val kind = if (test.killed) KILLED else COVERED
            val at = listOfNotNull(test.file, test.line).joinToString(":")
            return listOf(kind, test.name, "($at)").joinToString(" ")
        }

        private const val KILLED = "killed by"
        private const val COVERED = "covered by"

        /** Opens [test] in the editor; false when its file cannot be found. */
        fun open(project: Project, paths: ReportPaths, test: RelatedTest): Boolean {
            val vf = runCatching { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(paths.resolve(test.file)) }.getOrNull() ?: return false
            OpenFileDescriptor(project, vf, (test.line ?: 1) - 1, 0).navigate(true)
            return true
        }
    }
}
