package pl.rynasiewicz.mutationtesting.toolwindow

import com.intellij.icons.AllIcons
import com.intellij.ui.CheckboxTree
import com.intellij.ui.CheckboxTreeListener
import com.intellij.ui.CheckedTreeNode
import com.intellij.ui.SimpleTextAttributes
import pl.rynasiewicz.mutationtesting.model.FolderNode
import java.time.ZoneId
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

data class FolderItem(val node: FolderNode)

data class TestItem(val folder: String, val test: String)

/**
 * Folders with their related tests beneath them, all with checkboxes. Toggling a folder toggles every
 * test under it. Unticked tests are remembered per folder across reloads; everything else starts ticked.
 */
class FolderTree : CheckboxTree(Renderer(), CheckedTreeNode(), CheckPolicy(true, true, true, true)) {
    private val unticked = mutableMapOf<String, MutableSet<String>>()

    init {
        isRootVisible = true
        addCheckboxTreeListener(object : CheckboxTreeListener {
            override fun nodeStateChanged(node: CheckedTreeNode) {
                node.depthFirstEnumeration().toList().forEach { descendant ->
                    val test = descendant as? CheckedTreeNode ?: return@forEach
                    val item = test.userObject as? TestItem ?: return@forEach
                    val set = unticked.getOrPut(item.folder) { mutableSetOf() }
                    if (test.isChecked) set.remove(item.test) else set.add(item.test)
                }
            }
        })
    }

    fun show(root: FolderNode) {
        val expanded = expandedFolders()
        model = DefaultTreeModel(build(root))
        restoreExpanded(expanded.ifEmpty { setOf(root.path) })
    }

    /** The folder's related tests, nested or own files only, minus the ones unticked. */
    fun tickedTests(folder: FolderNode, nested: Boolean): List<String> {
        val off = unticked[folder.path].orEmpty()
        return (if (nested) folder.nestedTests else folder.ownTests).filterNot { it in off }
    }

    val selectedItem: Any?
        get() = (selectionPath?.lastPathComponent as? DefaultMutableTreeNode)?.userObject

    private fun build(folder: FolderNode): CheckedTreeNode {
        val node = CheckedTreeNode(FolderItem(folder))
        val children = folder.children.map(::build)
        children.forEach(node::add)
        val off = unticked[folder.path].orEmpty()
        folder.nestedTests.forEach { test ->
            node.add(CheckedTreeNode(TestItem(folder.path, test)).apply { isChecked = test !in off })
        }
        node.isChecked = folderChecked(node.children().toList().map { (it as CheckedTreeNode).isChecked })
        return node
    }

    private fun expandedFolders(): Set<String> {
        val root = model.root as? DefaultMutableTreeNode ?: return emptySet()
        return getExpandedDescendants(TreePath(root))?.toList().orEmpty()
            .mapNotNull { ((it.lastPathComponent as DefaultMutableTreeNode).userObject as? FolderItem)?.node?.path }
            .toSet()
    }

    private fun restoreExpanded(paths: Set<String>) {
        val root = model.root as DefaultMutableTreeNode
        root.depthFirstEnumeration().toList().map { it as DefaultMutableTreeNode }
            .filter { (it.userObject as? FolderItem)?.node?.path in paths }
            .forEach { expandPath(TreePath(it.path)) }
    }

    private class Renderer : CheckboxTreeCellRenderer() {
        override fun customizeRenderer(
            tree: JTree, value: Any, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean,
        ) {
            when (val item = (value as? DefaultMutableTreeNode)?.userObject) {
                is FolderItem -> {
                    textRenderer.icon = AllIcons.Nodes.Folder
                    textRenderer.append(folderName(item.node.path))
                    textRenderer.append("  " + lastRunLabel(item.node.lastRun, ZoneId.systemDefault()), SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }
                is TestItem -> {
                    textRenderer.icon = AllIcons.RunConfigurations.TestState.Run
                    textRenderer.append(testName(item.test))
                    textRenderer.toolTipText = item.test
                }
            }
        }
    }
}
