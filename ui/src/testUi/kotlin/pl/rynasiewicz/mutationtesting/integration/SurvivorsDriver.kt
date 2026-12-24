package pl.rynasiewicz.mutationtesting.integration

import com.intellij.driver.client.Driver
import com.intellij.driver.client.Remote
import com.intellij.driver.client.service
import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.components.elements.JListUiComponent
import com.intellij.driver.sdk.ui.ui

@Remote("javax.swing.JList")
interface JListRef {
    fun setSelectedIndex(index: Int)
    fun getCellBounds(from: Int, to: Int): RectangleRef
}

@Remote("java.awt.Rectangle")
interface RectangleRef {
    fun getX(): Double
    fun getY(): Double
}

@Remote("java.awt.event.MouseEvent")
interface MouseEventRef

@Remote("com.intellij.openapi.actionSystem.AnAction")
interface AnActionRef

@Remote("com.intellij.openapi.actionSystem.impl.ActionMenuItem")
interface ActionMenuItemRef {
    fun getAnAction(): AnActionRef
}

@Remote("com.intellij.openapi.actionSystem.ActionManager")
interface ActionManagerRef {
    fun tryToExecute(action: AnActionRef, event: MouseEventRef?, component: ComponentRef, place: String, now: Boolean): ActionCallbackRef
}

@Remote("com.intellij.openapi.util.ActionCallback")
interface ActionCallbackRef {
    fun isDone(): Boolean
    fun isRejected(): Boolean
}

@Remote("javax.swing.MenuSelectionManager")
interface MenuSelectionManagerRef {
    fun defaultManager(): MenuSelectionManagerRef
    fun clearSelectedPath()
}

@Remote("java.awt.Component")
interface ComponentRef {
    fun dispatchEvent(event: MouseEventRef)
}

/** The Explorer's Survivors list, whose actions live in its context menu only. */
class Survivors(private val driver: Driver) {
    private val list: JListUiComponent get() = driver.ui.x("//div[contains(@javaclass,'survivors')]", JListUiComponent::class.java)

    /** The listed survivors as "<file> line <n> . Replaced ...". */
    fun items(): List<String> = list.items

    /** Waits for a survivor containing [text], then selects the first such row. */
    fun select(text: String) {
        IdeScenario.eventually("a survivor containing '$text'", describe = { "items: ${runCatching { items() }}" }) { items().any { it.contains(text) } }
        val index = items().indexOfFirst { it.contains(text) }
        val ref = driver.cast(list.component, JListRef::class)
        driver.withContext(OnDispatcher.EDT) { ref.setSelectedIndex(index) }
    }

    /**
     * Opens the list's context menu by dispatching the popup-trigger press the platform's PopupHandler listens for (no
     * mouse, no focus needed) and returns the menu's item names with whether each is enabled.
     */
    fun menu(): Map<String, Boolean> {
        val component = driver.cast(list.component, ComponentRef::class)
        driver.withContext(OnDispatcher.EDT) {
            val event = driver.new(MouseEventRef::class, list.component, MOUSE_PRESSED, System.currentTimeMillis(), 0, 10, 10, 1, true)
            component.dispatchEvent(event)
        }
        IdeScenario.eventually("the Survivors context menu") { items(emptyOk = true).isNotEmpty() }
        return items(emptyOk = true).associateWith { entry(it).isEnabled() }
    }

    /** Closes any open context menu. */
    fun closeMenu() {
        driver.withContext(OnDispatcher.EDT) { driver.utility(MenuSelectionManagerRef::class).defaultManager().clearSelectedPath() }
    }

    /**
     * Selects a survivor ([reselect]), opens the context menu and runs [name], retrying the whole sequence while the menu
     * shows it disabled or the platform rejects the action. The panel clears the list selection whenever it reloads and
     * works out which entries apply on a pooled thread after each selection; neither is observable, so a stale
     * selection shows up only as a disabled entry. Returns the menu that was used.
     */
    fun perform(name: String, reselect: () -> Unit): Map<String, Boolean> {
        var last: Map<String, Boolean> = emptyMap()
        repeat(MENU_ATTEMPTS) {
            reselect()
            last = menu()
            if (last[name] == true) {
                // Queued, not run at once (now = false): wait until the platform has run or rejected it.
                val callback = choose(name)
                IdeScenario.eventually("'$name' run or rejected") { callback.isDone() || callback.isRejected() }
                if (!callback.isRejected()) return last
            }
            closeMenu()
        }
        throw AssertionError("'$name' could not be run from the Survivors menu; last menu: $last")
    }

    private fun menuEntries() = driver.ui.xx("//div[@class='ActionMenuItem']").list()

    private fun items(emptyOk: Boolean): List<String> = menuEntries().map { it.getAllTexts().joinToString("") { t -> t.text }.trim() }.filter { it.isNotEmpty() || emptyOk }

    private fun entry(name: String): UiComponent = menuEntries().first { it.getAllTexts().joinToString("") { t -> t.text }.trim() == name }

    /**
     * Runs the action behind [name] in the open context menu with the list as its context, the way a click on the menu
     * item would; the menu item itself is not clicked (a click on a popup item is not delivered to a driver-held button).
     */
    fun choose(name: String): ActionCallbackRef {
        val action = driver.cast(entry(name).component, ActionMenuItemRef::class).getAnAction()
        val manager = driver.service(ActionManagerRef::class)
        val component = driver.cast(list.component, ComponentRef::class)
        return driver.withContext(OnDispatcher.EDT) { manager.tryToExecute(action, null, component, "MutationSurvivorsTest", false) }
    }

    private companion object {
        const val MOUSE_PRESSED = 501
        const val MENU_ATTEMPTS = 8
    }
}
