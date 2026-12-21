package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.awt.Component
import java.awt.Container
import javax.swing.JLabel

class ExplorerPreferencesPlatformTest : BasePlatformTestCase() {
    override fun tearDown() {
        try {
            PropertiesComponent.getInstance().unsetValue(ExplorerPreferences.SHOW_RELATED_TESTS_KEY)
        } finally {
            super.tearDown()
        }
    }

    fun `test the Related tests section is shown by default`() {
        PropertiesComponent.getInstance().unsetValue(ExplorerPreferences.SHOW_RELATED_TESTS_KEY)
        assertTrue(ExplorerPreferences.showRelatedTests)
    }

    fun `test the preference round-trips`() {
        ExplorerPreferences.showRelatedTests = false
        assertFalse(ExplorerPreferences.showRelatedTests)
        ExplorerPreferences.showRelatedTests = true
        assertTrue(ExplorerPreferences.showRelatedTests)
    }

    fun `test the panel shows the Related tests header when the preference is on`() {
        ExplorerPreferences.showRelatedTests = true
        assertTrue(hasRelatedTestsHeader())
    }

    fun `test the panel omits the Related tests pane when the preference is off`() {
        ExplorerPreferences.showRelatedTests = false
        assertFalse(hasRelatedTestsHeader())
    }

    fun `test the settings page applies and reverts the checkbox`() {
        val page = ExplorerPreferencesConfigurable()
        try {
            page.createComponent()
            assertFalse(page.isModified)
            ExplorerPreferences.showRelatedTests = false
            assertTrue(page.isModified)
            page.reset()
            assertFalse(page.isModified)
            assertFalse(page.box!!.isSelected)
        } finally {
            page.disposeUIResources()
        }
    }

    fun `test apply stores the ticked state`() {
        ExplorerPreferences.showRelatedTests = true
        val page = ExplorerPreferencesConfigurable()
        try {
            page.createComponent()
            page.box!!.isSelected = false
            assertTrue(page.isModified)
            page.apply()
            assertFalse(ExplorerPreferences.showRelatedTests)
            assertFalse(page.isModified)
        } finally {
            page.disposeUIResources()
        }
    }

    private fun hasRelatedTestsHeader(): Boolean {
        val panel = ExplorerPanel(project)
        try {
            return labels(panel).any { it.contains("Related tests") }
        } finally {
            Disposer.dispose(panel)
        }
    }

    private fun labels(c: Component): List<String> = buildList {
        if (c is JLabel) add(c.text.orEmpty())
        if (c is Container) c.components.forEach { addAll(labels(it)) }
    }
}
