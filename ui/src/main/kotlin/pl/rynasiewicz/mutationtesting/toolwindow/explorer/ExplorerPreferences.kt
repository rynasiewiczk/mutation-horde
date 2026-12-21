package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.ide.util.PropertiesComponent

/**
 * Global (application-wide) Explorer preferences. When [showRelatedTests] is off the Related tests pane is not
 * built into the window; every related test then stays selected, so a run uses all of them.
 */
object ExplorerPreferences {
    const val SHOW_RELATED_TESTS_KEY = "mutation.explorer.showRelatedTests"
    const val SHOW_RELATED_TESTS_DEFAULT = false

    var showRelatedTests: Boolean
        get() = PropertiesComponent.getInstance().getBoolean(SHOW_RELATED_TESTS_KEY, SHOW_RELATED_TESTS_DEFAULT)
        set(value) = PropertiesComponent.getInstance().setValue(SHOW_RELATED_TESTS_KEY, value, SHOW_RELATED_TESTS_DEFAULT)
}
