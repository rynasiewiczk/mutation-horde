package pl.rynasiewicz.mutationtesting.toolwindow

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.tree.TreeUtil
import pl.rynasiewicz.mutationtesting.model.FolderNode
import pl.rynasiewicz.mutationtesting.model.Survivor
import java.awt.BorderLayout
import java.awt.datatransfer.StringSelection
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.nio.file.Path
import javax.swing.Icon
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel

/**
 * The surviving mutants of one folder's latest run, laid out like Rider's test runner: selecting a
 * node shows its full text on the right; double-click or Enter opens its file at the line. The
 * right pane's toolbar opens the code or its test, or copies a Claude prompt to investigate it.
 */
class SurvivorsPanel(private val project: Project, private val appRoot: () -> Path) : JPanel(BorderLayout()) {
    private val tree = Tree(DefaultTreeModel(DefaultMutableTreeNode("Select a folder"))).apply {
        isRootVisible = true
        cellRenderer = Renderer()
    }

    private val details = JBTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        border = JBUI.Borders.empty(4)
    }

    private var folder: FolderNode? = null

    init {
        val actions = DefaultActionGroup(
            SurvivorAction("Open Code", AllIcons.Actions.EditSource, ::open),
            SurvivorAction("Open Test", AllIcons.Nodes.Test, ::openTest),
            SurvivorAction("Copy Claude Prompt", AllIcons.Actions.Copy, ::copyPrompt),
        )
        val toolbar = ActionManager.getInstance().createActionToolbar("DartMutationSurvivors", actions, true)
            .also { it.targetComponent = this }
        val right = JPanel(BorderLayout()).apply {
            add(toolbar.component, BorderLayout.NORTH)
            add(ScrollPaneFactory.createScrollPane(details), BorderLayout.CENTER)
        }
        add(OnePixelSplitter(false, 0.5f).apply {
            firstComponent = ScrollPaneFactory.createScrollPane(tree)
            secondComponent = right
        }, BorderLayout.CENTER)
        tree.addTreeSelectionListener { showDetails() }
        tree.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2) selectedSurvivor()?.let(::open)
            }
        })
        tree.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER) selectedSurvivor()?.let(::open)
            }
        })
    }

    private fun selectedItem() = (tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject

    private fun selectedSurvivor() = selectedItem() as? Survivor

    private fun showDetails() {
        details.text = when (val item = selectedItem()) {
            is Survivor -> survivorDetails(item)
            is SurvivorGroup -> groupDetails(item)
            else -> ""
        }
        details.caretPosition = 0
    }

    fun show(folder: FolderNode?) {
        this.folder = folder
        val run = folder?.lastRun
        val title = when {
            folder == null -> "Select a folder"
            run == null -> "${folder.path}: not run yet"
            run.failed -> "${folder.path}: latest run failed (${run.outcome})"
            else -> "${folder.path}: ${run.survivors.size} survivor(s) in the latest run"
        }
        val root = DefaultMutableTreeNode(title)
        groupSurvivors(run?.survivors.orEmpty()).forEach { group ->
            root.add(DefaultMutableTreeNode(group).apply { group.survivors.forEach { add(DefaultMutableTreeNode(it)) } })
        }
        tree.model = DefaultTreeModel(root)
        details.text = ""
        TreeUtil.expandAll(tree)
    }

    private fun find(relative: String): VirtualFile? =
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(survivorPath(appRoot(), relative))

    private fun open(s: Survivor) {
        val file = find(s.file) ?: return
        val (line, column) = editorPosition(s)
        OpenFileDescriptor(project, file, line, column).navigate(true)
    }

    /** The tests the latest run used: nested for a recursive run, the folder's own otherwise. */
    private fun relatedTests(): List<String> {
        val f = folder ?: return emptyList()
        return if (f.lastRun?.nested == false) f.ownTests else f.nestedTests
    }

    private fun openTest(s: Survivor) {
        val tests = survivorTests(s, relatedTests())
        val navigate = { test: String ->
            find(test)?.let { file ->
                val lines = FileDocumentManager.getInstance().getDocument(file)?.text?.lines().orEmpty()
                OpenFileDescriptor(project, file, testLineFor(sourceLine(s), lines), 0).navigate(true)
            }
        }
        when (tests.size) {
            0 -> return
            1 -> navigate(tests.single())
            else -> JBPopupFactory.getInstance().createPopupChooserBuilder(tests)
                .setTitle("Open Test")
                .setItemChosenCallback { navigate(it) }
                .createPopup()
                .showInCenterOf(details)
        }
    }

    /** The text of the line [s] mutated, or null when its file or line is gone. */
    private fun sourceLine(s: Survivor): String? =
        find(s.file)?.let { FileDocumentManager.getInstance().getDocument(it) }?.let { doc ->
            val line = s.line - 1
            if (line !in 0 until doc.lineCount) null
            else doc.getText(TextRange(doc.getLineStartOffset(line), doc.getLineEndOffset(line)))
        }

    private fun copyPrompt(s: Survivor) {
        CopyPasteManager.getInstance().setContents(StringSelection(survivorPrompt(s, survivorTests(s, relatedTests()), sourceLine(s))))
    }

    private inner class SurvivorAction(text: String, icon: Icon, private val run: (Survivor) -> Unit) :
        DumbAwareAction(text, null, icon) {
        override fun getActionUpdateThread() = ActionUpdateThread.EDT
        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = selectedSurvivor() != null
        }
        override fun actionPerformed(e: AnActionEvent) {
            selectedSurvivor()?.let(run)
        }
    }

    private class Renderer : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(
            tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean,
        ) {
            when (val item = (value as? DefaultMutableTreeNode)?.userObject) {
                is SurvivorGroup -> {
                    icon = AllIcons.FileTypes.Any_type
                    append(item.file)
                    append("  ${item.survivors.size}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }
                is Survivor -> {
                    icon = AllIcons.General.Warning
                    append(survivorLabel(item))
                    append("  ${item.description}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }
                else -> append(item.toString())
            }
        }
    }
}
