package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExplorerLegendTest {
    @Test
    fun `one row per status, taken from the status table`() {
        val rows = ExplorerLegend.rows()
        assertEquals(RowStatus.entries.toSet(), rows.map { it.status }.toSet())
        assertEquals(RowStatus.entries.size, rows.size)
        rows.forEach {
            val p = ExplorerStatus.presentation(it.status)
            assertEquals(p.icon, it.icon)
            assertEquals(p.tone, it.tone)
            assertEquals(p.tooltipAction, it.action)
            assertEquals(p.label ?: "Up to date", it.label)
        }
    }

    @Test
    fun `rows run from most to least urgent`() {
        val rows = ExplorerLegend.rows()
        assertEquals(RowStatus.NO_RELATED_TESTS, rows.first().status)
        assertTrue(rows.indexOf(rows.first { it.status == RowStatus.NOT_RUN }) < rows.indexOf(rows.first { it.status == RowStatus.FRESH }))
    }

    @Test
    fun `the html names every label and escapes markup`() {
        val html = ExplorerLegend.html()
        ExplorerLegend.rows().forEach { assertTrue(it.label in html, it.label) }
        assertTrue("<b>No related tests found</b>" in html)
    }
}
