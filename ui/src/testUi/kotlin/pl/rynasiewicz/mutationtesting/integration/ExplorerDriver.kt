package pl.rynasiewicz.mutationtesting.integration

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.sdk.getToolWindow
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.elements.JTreeUiComponent
import com.intellij.driver.sdk.ui.ui

@Remote("javax.swing.JTree")
interface JTreeRef {
    fun getRowCount(): Int
    fun expandRow(row: Int)
    fun setSelectionRow(row: Int)
}

@Remote("com.intellij.openapi.actionSystem.impl.ActionButton")
interface ActionButtonRef {
    fun click()
}

/** The Mutation Explorer, driven through Swing state on the EDT (see [click] for why not the mouse). */
class Explorer(private val driver: Driver) {
    private val root: UiComponent get() = driver.ui.x("//div[@class='ExplorerPanel']")

    /** Shows the tool window; the tree has loaded when it lists rows. */
    fun open() {
        driver.withContext(OnDispatcher.EDT) { driver.getToolWindow("Mutation Explorer").show() }
        IdeScenario.eventually("the Explorer tool window") { root.present() }
    }

    private fun tree(): JTreeUiComponent = root.x(JTreeUiComponent::class.java) { byClass("Tree") }

    /** The Explorer's tree rows as text, expanded paths only. */
    fun rows(): List<String> = tree().collectExpandedPathsAsStrings()

    /** Expands every row, then selects the first row whose text equals [text]. */
    fun select(text: String) {
        val tree = tree()
        val ref = driver.cast(tree.component, JTreeRef::class)
        driver.withContext(OnDispatcher.EDT) {
            var row = 0
            while (row < ref.getRowCount()) ref.expandRow(row++)
        }
        IdeScenario.eventually("a tree row '$text'", describe = { "rows: ${rows()}" }) {
            val index = tree.collectExpandedPaths().firstOrNull { it.path.lastOrNull()?.let { l -> l == text || l.startsWith("$text ") } == true }?.row ?: return@eventually false
            driver.withContext(OnDispatcher.EDT) { ref.setSelectionRow(index) }
            true
        }
    }

    /** What the Explorer shows now: the tree rows, the selection, and whether [name] is enabled. */
    fun state(name: String): String {
        val tree = tree()
        val selected = runCatching { tree.collectSelectedPaths().map { it.path } }
        val enabled = runCatching { root.x(UiComponent::class.java) { byAccessibleName(name) }.isEnabled() }
        return "rows=${rows()} selected=$selected $name enabled=$enabled"
    }

    /** Presses the toolbar button named [name] (the action's text). */
    fun press(name: String) {
        val button = root.x(UiComponent::class.java) { byAccessibleName(name) }
        val ref = driver.cast(button.component, ActionButtonRef::class)
        driver.withContext(OnDispatcher.EDT) { ref.click() }
    }
}
