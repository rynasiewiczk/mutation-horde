package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

class PrerequisiteReportTest {
    private val java = AdapterDescriptors.bundled().first { it.id == "pit-maven" }.prerequisites.first { it.id == "java" }
    private val descriptor = AdapterDescriptors.bundled().first { it.id == "pit-maven" }

    private fun result(status: PrerequisiteCheck.Status, found: String? = null, detail: String? = null) =
        PrerequisiteCheck.Result(java, status, "fix it", found, detail)

    private fun row(status: PrerequisiteCheck.Status, checking: Boolean = false) =
        PrerequisiteGuide.Row(
            PrerequisiteGuide.Workspace("ws", Path.of("."), descriptor), result(status), null, emptyList(), null, checking = checking,
        )

    @Test
    fun `a line is the status in words with the hint, the workspace name only when given`() {
        val tooOld = result(PrerequisiteCheck.Status.TOO_OLD, "11", "11 is below 17")

        val plain = PrerequisiteReport.line(null, tooOld)
        assertEquals("${java.description}: ${PrerequisiteGuide.statusLabel(tooOld)}. fix it", plain)
        assertTrue("Too old" in plain && "TOO_OLD" !in plain, plain)
        assertTrue("(11 is below 17)" !in plain, plain)
        assertTrue(PrerequisiteReport.line("ws", tooOld, detail = true).startsWith("ws: ${java.description}: "))
        assertTrue("(11 is below 17)" in PrerequisiteReport.line("ws", tooOld, detail = true))
        assertTrue("Installed 17" in PrerequisiteReport.line(null, result(PrerequisiteCheck.Status.OK, "17")))
    }

    @Test
    fun `Preview lists rows that need attention or are being checked, not OK or setup-created ones`() {
        val rows = listOf(
            row(PrerequisiteCheck.Status.OK),
            row(PrerequisiteCheck.Status.WILL_RUN_IN_SETUP),
            row(PrerequisiteCheck.Status.MISSING),
        )

        val notes = PrerequisiteReport.previewNotes(rows)

        assertEquals(1, notes.size, notes.toString())
        assertTrue("Not found" in notes.single(), notes.toString())
        assertFalse(PrerequisiteReport.STILL_CHECKING_NOTE in notes)
        assertTrue(PrerequisiteReport.STILL_CHECKING_NOTE in PrerequisiteReport.previewNotes(rows + row(PrerequisiteCheck.Status.OK, checking = true)))
    }
}
