package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.UIUtil
import pl.rynasiewicz.mutationtesting.controller.ProcessGitRunner
import java.nio.file.Path
import javax.swing.JComponent

/** What the base prompt needs from git and the project, gathered before it opens. */
class DiffBaseChoices(val initial: String, val recents: List<String>, val refs: List<String>) {
    companion object {
        private const val KEY = "pl.rynasiewicz.mutationtesting.diffBases"

        fun recents(project: Project): List<String> = PropertiesComponent.getInstance(project).getList(KEY).orEmpty()

        fun remember(project: Project, base: String) {
            PropertiesComponent.getInstance(project).setList(KEY, DiffBase.remember(recents(project), base))
        }

        /** Reads the remote head and the refs under a progress dialog, so a slow git never freezes the IDE. */
        fun load(project: Project, dir: Path): DiffBaseChoices {
            val recents = recents(project)
            var head: String? = null
            var refs: List<String> = emptyList()
            ProgressManager.getInstance().runProcessWithProgressSynchronously({
                val indicator: ProgressIndicator? = ProgressManager.getInstance().progressIndicator
                val git = DiffBaseGit(ProcessGitRunner(isCancelled = { indicator?.isCanceled == true }))
                head = git.remoteHead(dir)
                refs = git.refs(dir)
            }, "Reading branches…", true, project)
            return DiffBaseChoices(DiffBase.defaultBase(recents.firstOrNull(), head), recents, refs)
        }
    }
}

/** Asks for the base of a Diff run: validates the text inline, and checks it with `git rev-parse --verify` under progress on OK. */
class DiffBaseDialog(private val project: Project, private val dir: Path, choices: DiffBaseChoices) : DialogWrapper(project) {
    private val base = ComboBox<String>().apply {
        isEditable = true
        (choices.recents + choices.refs).distinct().forEach(::addItem)
        selectedItem = choices.initial
    }

    /** The accepted base, trimmed; set once the dialog closes with OK. */
    var chosen: String? = null
        private set

    init {
        title = ExplorerActions.RUN_SINCE.removeSuffix("…")
        setOKButtonText("Run")
        init()
    }

    private fun text(): String = (base.editor.item as? String ?: base.selectedItem as? String).orEmpty()

    override fun createCenterPanel(): JComponent = FormBuilder.createFormBuilder()
        .addLabeledComponent(DiffBase.LABEL, base)
        .addComponentToRightColumn(JBLabel(DiffBase.COMMENT).apply {
            componentStyle = UIUtil.ComponentStyle.SMALL
            foreground = UIUtil.getContextHelpForeground()
        })
        .panel

    override fun getPreferredFocusedComponent(): JComponent = base

    override fun doValidate(): ValidationInfo? = DiffBase.validate(text())?.let { ValidationInfo(it, base) }

    override fun doOKAction() {
        val candidate = text().trim()
        if (DiffBase.validate(candidate) != null) return
        var check: BaseCheck = BaseCheck.Cancelled
        ProgressManager.getInstance().runProcessWithProgressSynchronously({
            val indicator: ProgressIndicator? = ProgressManager.getInstance().progressIndicator
            indicator?.isIndeterminate = true
            check = DiffBaseGit(ProcessGitRunner(isCancelled = { indicator?.isCanceled == true })).verify(dir, candidate)
        }, "Checking $candidate…", true, project)
        when (val result = check) {
            // Cancel is not a verdict: the dialog stays open as it was.
            BaseCheck.Cancelled -> return
            is BaseCheck.Unusable -> {
                setErrorText(result.problem, base)
                return
            }
            BaseCheck.Usable -> Unit
        }
        chosen = candidate
        super.doOKAction()
    }
}
