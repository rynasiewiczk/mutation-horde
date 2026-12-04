package pl.rynasiewicz.mutationtesting

import com.intellij.ide.util.PropertiesComponent
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import javax.swing.JComponent

/** A titled section the user can fold, built on the Kotlin UI DSL `collapsibleGroup` (not the deprecated HideableDecorator). */
object Collapsible {
    /** The expanded state is remembered under [persistKey] when given; [expandedByDefault] applies until the user toggles it. */
    fun of(title: String, content: JComponent, expandedByDefault: Boolean, persistKey: String? = null): JComponent = panel {
        val group = collapsibleGroup(title) {
            row { cell(content).align(Align.FILL).resizableColumn() }
        }
        group.expanded = persistKey?.let { PropertiesComponent.getInstance().getBoolean(it, expandedByDefault) } ?: expandedByDefault
        if (persistKey != null) group.addExpandedListener { PropertiesComponent.getInstance().setValue(persistKey, it, expandedByDefault) }
    }

    /** Property key of the Explorer's "Ignore audit" section. */
    const val AUDIT_KEY = "mutation.explorer.auditExpanded"
}
