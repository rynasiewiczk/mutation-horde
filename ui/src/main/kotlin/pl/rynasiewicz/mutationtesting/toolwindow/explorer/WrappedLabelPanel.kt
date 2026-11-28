package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import java.awt.BorderLayout
import java.awt.Dimension
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.text.View

/**
 * Hosts an HTML [JLabel] so its preferred height follows the width it is actually given.
 * A bare HTML label reports its unwrapped height, so in a BorderLayout.SOUTH slot a narrow pane
 * wraps it taller than allotted and it paints over the component above.
 */
class WrappedLabelPanel(private val label: JLabel) : JPanel(BorderLayout()) {
    init {
        add(label, BorderLayout.CENTER)
    }

    override fun getPreferredSize(): Dimension {
        val base = super.getPreferredSize()
        if (!label.isVisible) return base
        val view = label.getClientProperty("html") as? View ?: return base
        val insets = label.insets
        val iconWidth = label.icon?.let { it.iconWidth + label.iconTextGap } ?: 0
        val available = width - insets.left - insets.right - iconWidth
        if (width <= 0 || available <= 0) return base
        view.setSize(available.toFloat(), 0f)
        val textHeight = view.getPreferredSpan(View.Y_AXIS).toInt()
        val iconHeight = label.icon?.iconHeight ?: 0
        return Dimension(base.width, maxOf(textHeight, iconHeight) + insets.top + insets.bottom)
    }

    override fun getMinimumSize(): Dimension = Dimension(0, preferredSize.height)
}
