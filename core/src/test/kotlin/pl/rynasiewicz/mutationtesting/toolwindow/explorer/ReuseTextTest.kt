package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.history.ReusedFile
import java.time.ZoneOffset

class ReuseTextTest {
    private val day1 = 1_700_000_000_000L // 2023-11-14
    private val day2 = 1_700_100_000_000L // 2023-11-16

    @Test
    fun `a file node says when it was verified and how many hops it has made`() {
        assertEquals("reused - verified 2023-11-14 (hop 2/5)", ReuseText.fileNote(ReusedFile("r1", 2, day1), ZoneOffset.UTC))
    }

    @Test
    fun `the score tooltip counts reused files and names the oldest verification`() {
        val files = listOf(ReusedFile("r1", 1, day2), ReusedFile("r0", 3, day1))
        assertEquals("2 of 7 files reused, oldest verified 2023-11-14", ReuseText.scoreNote(files, 7, ZoneOffset.UTC))
    }

    @Test
    fun `nothing reused adds no tooltip line`() {
        assertNull(ReuseText.scoreNote(emptyList(), 4, ZoneOffset.UTC))
    }

    @Test
    fun `the note joins the score tooltip on its own line`() {
        assertEquals("1 killed\nnote", ReuseText.join("1 killed", "note"))
        assertEquals("note", ReuseText.join(null, "note"))
        assertEquals("1 killed", ReuseText.join("1 killed", null))
        assertNull(ReuseText.join(null, null))
    }

    @Test
    fun `the run-wide count is kept on the run's own target and dropped on a node scored from a covering run`() {
        val files = listOf(ReusedFile("r1", 1, day2))
        assertEquals("1 of 3 files reused, oldest verified 2023-11-16", ReuseText.runNote(true, files, 3, ZoneOffset.UTC))
        assertNull(ReuseText.runNote(false, files, 3, ZoneOffset.UTC))
    }
}
