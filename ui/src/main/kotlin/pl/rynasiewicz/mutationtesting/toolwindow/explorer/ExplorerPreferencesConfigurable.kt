package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.ui.components.JBCheckBox
import com.intellij.util.ui.FormBuilder
import javax.swing.JComponent

/** Settings | Tools | Mutation Settings | Explorer: the global preferences of the Mutation Explorer tool window. */
class ExplorerPreferencesConfigurable : SearchableConfigurable {
    internal var box: JBCheckBox? = null
        private set

    override fun getId(): String = "pl.rynasiewicz.mutationtestrunner.explorer"

    override fun getDisplayName(): String = "Explorer"

    override fun createComponent(): JComponent {
        val checkBox = JBCheckBox("Show related tests", ExplorerPreferences.showRelatedTests)
        box = checkBox
        return FormBuilder.createFormBuilder().addComponent(checkBox).addComponent(com.intellij.ui.components.JBLabel("Takes effect after the project is reopened. When hidden, a run uses all related tests.", com.intellij.util.ui.UIUtil.ComponentStyle.SMALL, com.intellij.util.ui.UIUtil.FontColor.BRIGHTER).apply { border = com.intellij.util.ui.JBUI.Borders.emptyLeft(com.intellij.util.ui.JBUI.scale(22)) }).addComponentFillVertically(javax.swing.JPanel(), 0).panel
    }

    override fun isModified(): Boolean = box?.isSelected?.let { it != ExplorerPreferences.showRelatedTests } == true

    override fun apply() {
        box?.let { ExplorerPreferences.showRelatedTests = it.isSelected }
    }

    override fun reset() {
        box?.isSelected = ExplorerPreferences.showRelatedTests
    }

    override fun disposeUIResources() {
        box = null
    }
}
