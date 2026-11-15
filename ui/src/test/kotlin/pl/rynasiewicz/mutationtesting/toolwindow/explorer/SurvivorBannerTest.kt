package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SurvivorBannerTest {
    private val three = listOf("a", "b", "c")

    @Test
    fun `no warnings and no update notice gives no banner`() {
        assertNull(SurvivorBanner.of(emptyList(), null, expanded = false))
        assertNull(SurvivorBanner.of(emptyList(), null, expanded = true))
    }

    @Test
    fun `n warnings collapse to a headline with Show and list nothing`() {
        val b = SurvivorBanner.of(three, null, expanded = false)!!
        assertEquals("3 warnings", b.summary)
        assertEquals("Show", b.toggle)
        assertEquals(emptyList<String>(), b.details)
    }

    @Test
    fun `one warning is singular`() {
        assertEquals("1 warning", SurvivorBanner.of(listOf("a"), null, expanded = false)!!.summary)
    }

    @Test
    fun `expanding lists every warning and offers Hide`() {
        val b = SurvivorBanner.of(three, null, expanded = true)!!
        assertEquals("3 warnings", b.summary)
        assertEquals("Hide", b.toggle)
        assertEquals(three, b.details)
    }

    @Test
    fun `an update notice alone is a banner without a warnings headline`() {
        val b = SurvivorBanner.of(emptyList(), "Adapter update available", expanded = false)!!
        assertEquals("Adapter update available", b.updateNotice)
        assertNull(b.summary)
        assertNull(b.toggle)
        assertEquals(emptyList<String>(), b.details)
    }

    @Test
    fun `the update notice and the warnings share one banner without duplication`() {
        val b = SurvivorBanner.of(listOf("Adapter update available", "x", "x"), "Adapter update available", expanded = true)!!
        assertEquals("Adapter update available", b.updateNotice)
        assertEquals(listOf("x"), b.details)
        assertEquals("1 warning", b.summary)
        assertEquals("Hide", b.toggle)
    }
}
