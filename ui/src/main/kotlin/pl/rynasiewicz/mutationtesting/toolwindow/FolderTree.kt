package pl.rynasiewicz.mutationtesting.toolwindow

import com.intellij.icons.AllIcons
import com.intellij.ui.CheckboxTree
import com.intellij.ui.CheckboxTreeListener
import com.intellij.ui.CheckedTreeNode
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleTextAttributes
import pl.rynasiewicz.mutationtesting.model.FolderNode
import pl.rynasiewicz.mutationtesting.run.MutantProgress
import pl.rynasiewicz.mutationtesting.run.RunMark
import pl.rynasiewicz.mutationtesting.run.TestStatus
import pl.rynasiewicz.mutationtesting.run.aggregateMark
import pl.rynasiewicz.mutationtesting.run.aggregateStatus
import java.time.ZoneId
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JTree
import javax.swing.SwingUtilities
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

data class FolderItem(val node: FolderNode)

data class TestItem(val folder: String, val test: String)

/** The live "mutant 4/30" row of a mutation run in progress. */
data class ProgressItem(val progress: MutantProgress)

/**
 * Folders with their related tests beneath them, all with checkboxes. Toggling a folder toggles every
 * test under it. Unticked tests are remembered per folder across reloads; everything else starts ticked.
 * A folder's files that have related tests are run-only rows between its subfolders and its tests: no
 * checkbox, and a file run uses all of the file's related tests.
 */
class FolderTree(
    private val onInlineRun: (item: Any, action: RunAction) -> Unit,
) : CheckboxTree(Renderer(), CheckedTreeNode(), CheckPolicy(true, true, true, true)) {
    private val unticked = mutableMapOf<String, MutableSet<String>>()

    /** The latest plain test run's result per test file, kept across reloads. */
    val statuses = mutableMapOf<String, TestStatus>()

    /** This session's mutation-run dots: per folder run, and per test from the latest run that used it. */
    var folderMarks: Map<String, RunMark> = emptyMap()
    var testMarks: Map<String, RunMark> = emptyMap()

    /** The folder and tests of the mutation run in progress; they show the spinner until it ends. */
    var mutatingFolder: String? = null
    var mutatingTests: Set<String> = emptySet()

    /** The worst dot of the folder's own run, its tests and its subfolders. */
    fun folderMark(folder: FolderNode): RunMark? = aggregateMark(
        listOf(folderMarks[folder.path]) + folder.nestedTests.map(testMarks::get) +
            folder.children.map(::folderMark) + folder.files.map(::folderMark),
    )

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
        addMouseListener(object : MouseAdapter() {
            // The context menu acts on the selection, so a right-click first selects the row under it.
            override fun mousePressed(e: MouseEvent) {
                if (!SwingUtilities.isRightMouseButton(e)) return
                val path = getClosestPathForLocation(e.x, e.y) ?: return
                if (!isPathSelected(path)) selectionPath = path
            }

            override fun mouseClicked(e: MouseEvent) {
                if (e.button != MouseEvent.BUTTON1 || e.clickCount != 1) return
                val path = getPathForLocation(e.x, e.y) ?: return
                val action = inlineActionAt(path, e.x) ?: return
                selectionPath = path
                onInlineRun((path.lastPathComponent as DefaultMutableTreeNode).userObject, action)
                e.consume()
            }
        })
    }

    /** The inline run button under [x] in [path]'s row, found by laying the renderer out over it. */
    private fun inlineActionAt(path: TreePath, x: Int): RunAction? {
        val bounds = getPathBounds(path) ?: return null
        val row = getRowForPath(path)
        val node = path.lastPathComponent
        val panel = cellRenderer.getTreeCellRendererComponent(
            this, node, isRowSelected(row), isExpanded(path), model.isLeaf(node), row, false,
        )
        panel.setBounds(bounds)
        panel.doLayout()
        val text = (cellRenderer as Renderer).textRenderer
        return text.getFragmentTagAt(x - bounds.x - text.x) as? RunAction
    }

    /** Shows the running mutant as a spinner row first under the folder being mutated; a reload drops it. */
    fun showProgress(progress: MutantProgress) {
        val folder = mutatingFolder ?: return
        val root = model.root as? DefaultMutableTreeNode ?: return
        val node = root.depthFirstEnumeration().toList().map { it as DefaultMutableTreeNode }
            .firstOrNull { (it.userObject as? FolderItem)?.node?.path == folder } ?: return
        val existing = node.children().toList().map { it as DefaultMutableTreeNode }.firstOrNull { it.userObject is ProgressItem }
        val treeModel = model as DefaultTreeModel
        if (existing != null) {
            existing.userObject = ProgressItem(progress)
            treeModel.nodeChanged(existing)
        } else {
            // A plain node: the checkbox policy only looks at CheckedTreeNodes.
            treeModel.insertNodeInto(DefaultMutableTreeNode(ProgressItem(progress)), node, 0)
            expandPath(TreePath(node.path))
        }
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
        // Plain nodes: the checkbox policy only looks at CheckedTreeNodes, so files never tick their folder.
        folder.files.forEach { node.add(DefaultMutableTreeNode(FolderItem(it))) }
        val off = unticked[folder.path].orEmpty()
        folder.nestedTests.forEach { test ->
            node.add(CheckedTreeNode(TestItem(folder.path, test)).apply { isChecked = test !in off })
        }
        node.isChecked = folderChecked(node.children().toList().filterIsInstance<CheckedTreeNode>().map { it.isChecked })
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
        fun inlineButtons(actions: List<RunAction>) {
            actions.forEach { action ->
                textRenderer.append("   ")
                textRenderer.append(inlineButtonLabel(action), SimpleTextAttributes.LINK_ATTRIBUTES, action)
            }
        }

        /** Green passed, red failed, blue modified since the run; nothing when not run this session. */
        fun dot(mark: RunMark?) {
            val color = when (mark) {
                RunMark.PASSED -> JBColor.GREEN
                RunMark.FAILED -> JBColor.RED
                RunMark.MODIFIED -> JBColor.BLUE
                null -> return
            }
            textRenderer.append("● ", SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, color))
        }

        /** The test-runner icons the IDE's own test tree uses. */
        private fun statusIcon(status: TestStatus?) = when (status) {
            TestStatus.RUNNING -> AnimatedIcon.Default.INSTANCE
            TestStatus.FAILED -> AllIcons.RunConfigurations.TestFailed
            TestStatus.PASSED -> AllIcons.RunConfigurations.TestPassed
            null -> null
        }

        /** A text badge for a finished "Run Tests" result, so it reads apart from the mutation run's dot. */
        private fun testBadge(status: TestStatus?) {
            val (text, color) = when (status) {
                TestStatus.PASSED -> "✔ tests passed" to JBColor.GREEN
                TestStatus.FAILED -> "✘ tests failed" to JBColor.RED
                else -> return
            }
            textRenderer.append("  $text", SimpleTextAttributes(SimpleTextAttributes.STYLE_ITALIC, color))
        }

        override fun customizeRenderer(
            tree: JTree, value: Any, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean,
        ) {
            when (val item = (value as? DefaultMutableTreeNode)?.userObject) {
                is FolderItem -> {
                    val statuses = (tree as FolderTree).statuses
                    val status = if (item.node.path == (tree as FolderTree).mutatingFolder) TestStatus.RUNNING
                    else aggregateStatus(item.node.nestedTests.map { statuses[it] })
                    textRenderer.icon = statusIcon(status) ?: if (item.node.isFile) AllIcons.FileTypes.Any_type else AllIcons.Nodes.Folder
                    dot(tree.folderMark(item.node))
                    textRenderer.append(folderName(item.node.path))
                    testBadge(status)
                    textRenderer.append("  " + lastRunLabel(item.node.lastRun, ZoneId.systemDefault()), SimpleTextAttributes.GRAYED_ATTRIBUTES)
                    inlineButtons(listOf(RunAction.MUTATION_RUN, RunAction.TEST_RUN))
                }
                is ProgressItem -> {
                    textRenderer.icon = AnimatedIcon.Default.INSTANCE
                    val (current, total) = item.progress
                    textRenderer.append("Mutant $current/${total ?: "?"}")
                }
                is TestItem -> {
                    val status = if (item.test in (tree as FolderTree).mutatingTests) TestStatus.RUNNING
                    else tree.statuses[item.test]
                    textRenderer.icon = statusIcon(status) ?: AllIcons.RunConfigurations.TestNotRan
                    dot(tree.testMarks[item.test])
                    textRenderer.append(testName(item.test))
                    testBadge(status)
                    inlineButtons(listOf(RunAction.TEST_RUN))
                    textRenderer.toolTipText = item.test
                }
            }
        }
    }
}
