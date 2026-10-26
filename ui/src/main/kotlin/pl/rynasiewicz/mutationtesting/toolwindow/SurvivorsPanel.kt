package pl.rynasiewicz.mutationtesting.toolwindow

import com.intellij.icons.AllIcons
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.tree.TreeUtil
import pl.rynasiewicz.mutationtesting.model.FolderNode
import pl.rynasiewicz.mutationtesting.model.Survivor
import java.awt.BorderLayout
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.nio.file.Path
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel

/** The surviving mutants of one folder's latest run; clicking one opens its file at the line. */
class SurvivorsPanel(private val project: Project, private val appRoot: () -> Path) : JPanel(BorderLayout()) {
    private val tree = Tree(DefaultTreeModel(DefaultMutableTreeNode("Select a folder"))).apply {
        isRootVisible = true
        cellRenderer = Renderer()
    }

    init {
        add(ScrollPaneFactory.createScrollPane(tree), BorderLayout.CENTER)
        tree.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val node = tree.getPathForLocation(e.x, e.y)?.lastPathComponent as? DefaultMutableTreeNode ?: return
                (node.userObject as? Survivor)?.let(::open)
            }
        })
    }

    fun show(folder: FolderNode?) {
        val run = folder?.lastRun
        val title = when {
            folder == null -> "Select a folder"
            run == null -> "${folder.path}: not run yet"
            else -> "${folder.path}: ${run.survivors.size} survivor(s) in the latest run"
        }
        val root = DefaultMutableTreeNode(title)
        groupSurvivors(run?.survivors.orEmpty()).forEach { group ->
            root.add(DefaultMutableTreeNode(group).apply { group.survivors.forEach { add(DefaultMutableTreeNode(it)) } })
        }
        tree.model = DefaultTreeModel(root)
        TreeUtil.expandAll(tree)
    }

    private fun open(s: Survivor) {
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(survivorPath(appRoot(), s.file)) ?: return
        val (line, column) = editorPosition(s)
        OpenFileDescriptor(project, file, line, column).navigate(true)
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
