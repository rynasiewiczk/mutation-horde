package pl.rynasiewicz.mutationtesting.integration

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.sdk.getToolWindow
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.elements.JTreeUiComponent
import com.intellij.driver.sdk.ui.ui
import kotlin.time.Duration.Companion.seconds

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

    /** Expands every row (a refresh rebuilds the tree collapsed). */
    fun expandAll() {
        val ref = driver.cast(tree().component, JTreeRef::class)
        driver.withContext(OnDispatcher.EDT) {
            var row = 0
            while (row < ref.getRowCount()) ref.expandRow(row++)
        }
    }

    /** The tree rows with every folder expanded. */
    fun allRows(): List<String> {
        expandAll()
        return rows()
    }

    /** Expands every row, then selects the first row whose text equals [text]. */
    fun select(text: String) {
        val tree = tree()
        val ref = driver.cast(tree.component, JTreeRef::class)
        expandAll()
        IdeScenario.eventually("a tree row '$text'", describe = { "rows: ${rows()}" }) {
            expandAll()
            val index = tree.collectExpandedPaths().firstOrNull { it.path.lastOrNull()?.let { l -> l == text || l.startsWith("$text ") } == true }?.row ?: return@eventually false
            driver.withContext(OnDispatcher.EDT) { ref.setSelectionRow(index) }
            true
        }
    }

    /** Whether the toolbar button named [name] is enabled. */
    fun isEnabled(name: String): Boolean = root.x(UiComponent::class.java) { byAccessibleName(name) }.isEnabled()

    /** What the Explorer shows now, for a failure message. */
    fun state(name: String): String = "rows=${rows()} selected=${runCatching { tree().collectSelectedPaths().map { it.path } }} $name enabled=${runCatching { isEnabled(name) }}"

    /** Presses the toolbar button named [name] (the action's text). */
    fun press(name: String) {
        val button = root.x(UiComponent::class.java) { byAccessibleName(name) }
        val ref = driver.cast(button.component, ActionButtonRef::class)
        driver.withContext(OnDispatcher.EDT) { ref.click() }
    }

    /** Runs the whole `src` target and waits until [reports] stored reports (each with its history entry) exist. */
    fun runSrc(store: RunStore, reports: Int) {
        select("src")
        IdeScenario.eventually("Run enabled", describe = { state("Run") }) { isEnabled("Run") }
        press("Run")
        IdeScenario.eventually("$reports stored report(s)", 300.seconds, describe = { "files: ${store.files()}" }) { store.reports().size == reports && store.entries().size == reports }
        press("Refresh")
        IdeScenario.eventually("the Explorer shows the run", describe = { "rows: ${allRows()}" }) { allRows().any { it.contains("math.js") && it.contains("%") } }
        // A refresh rebuilds the tree and drops its selection, which the Survivors actions need.
        select("src")
    }

    /** Refreshes and waits until the tree is rebuilt, with every folder expanded. */
    fun refreshAndExpand() {
        press("Refresh")
        IdeScenario.eventually("the tree after a refresh", describe = { "rows: ${allRows()}" }) { allRows().any { it.contains("math.js") } }
        select("src")
    }

    /** Presses Audit Ignores on the selected target and waits until [reports] stored reports exist. */
    fun audit(store: RunStore, reports: Int) {
        select("src")
        IdeScenario.eventually("Audit Ignores enabled", describe = { state("Audit Ignores") }) { isEnabled("Audit Ignores") }
        press("Audit Ignores")
        IdeScenario.eventually("$reports stored report(s)", 300.seconds, describe = { "files: ${store.files()}" }) { store.reports().size == reports && store.entries().size == reports }
    }

    /**
     * Runs [target] (a tree row) and waits until [reports] stored reports exist; true when an adapter process was seen
     * while waiting (a run that reuses every file starts none).
     */
    fun runTarget(target: String, project: java.nio.file.Path, store: RunStore, reports: Int): Boolean {
        val adapter = AdapterProcess(project)
        select(target)
        IdeScenario.eventually("Run enabled", describe = { state("Run") }) { isEnabled("Run") }
        press("Run")
        var started = false
        IdeScenario.eventually("$reports stored report(s)", 300.seconds, describe = { "files: ${store.files()}" }) {
            if (adapter.eventsFile() != null) started = true
            store.reports().size == reports && store.entries().size == reports
        }
        press("Refresh")
        IdeScenario.eventually("the tree after the run", describe = { "rows: ${allRows()}" }) { allRows().any { it.contains("math.js") } }
        return started
    }
}
