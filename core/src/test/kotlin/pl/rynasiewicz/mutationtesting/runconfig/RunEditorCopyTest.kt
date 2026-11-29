package pl.rynasiewicz.mutationtesting.runconfig

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.MutationTerms
import pl.rynasiewicz.mutationtesting.config.ConfigLabels

class RunEditorCopyTest {
    @Test
    fun `the editor says Include subfolders and Mutant sample`() {
        assertEquals("Include subfolders:", RunEditorLabels.NESTED)
        assertEquals("Mutant sample:", RunEditorLabels.SAMPLE)
    }

    @Test
    fun `every editor field has a non-blank comment`() {
        val comments = listOf(
            RunEditorComments.WORKSPACE,
            RunEditorComments.TARGET,
            RunEditorComments.TESTS,
            RunEditorComments.SAMPLE,
            RunEditorComments.NESTED,
            RunEditorComments.TIMEOUT,
            RunEditorComments.JOBS,
        )
        comments.forEach { assertTrue(it.isNotBlank() && it.endsWith("."), it) }
    }

    @Test
    fun `the timeout label is the catalogue label with its unit, plus the colon`() {
        val catalogue = ConfigLabels.forPointer("/workspaces/0/defaults/timeout")!!.label
        assertEquals("$catalogue:", RunEditorLabels.TIMEOUT)
        assertEquals(MutationTerms.label(MutationTerms.PER_MUTANT_TIMEOUT), RunEditorLabels.TIMEOUT)
        assertTrue("(seconds)" in RunEditorLabels.TIMEOUT)
    }

    @Test
    fun `jobs reads the same in the editor and the catalogue`() {
        assertEquals(MutationTerms.label(ConfigLabels.forPointer("/workspaces/1/defaults/jobs")!!.label), RunEditorLabels.JOBS)
    }

    @Test
    fun `the sample comment says random and estimate`() {
        assertTrue("random" in RunEditorComments.SAMPLE, RunEditorComments.SAMPLE)
        assertTrue("estimate" in RunEditorComments.SAMPLE, RunEditorComments.SAMPLE)
    }

    @Test
    fun `the timeout comment names Timeout detected`() {
        assertTrue("Timeout (detected)" in RunEditorComments.TIMEOUT, RunEditorComments.TIMEOUT)
    }

    @Test
    fun `the timeout label gives the unit and the comment does not overstate the score effect`() {
        assertTrue("seconds" in RunEditorLabels.TIMEOUT, RunEditorLabels.TIMEOUT)
        assertTrue("can change the score" in RunEditorComments.TIMEOUT, RunEditorComments.TIMEOUT)
    }

    @Test
    fun `the catalogue sample help says the score is an estimate`() {
        val help = ConfigLabels.forPointer("/workspaces/0/defaults/sample")!!.help
        assertTrue("estimate" in help && "can change between runs" in help, help)
    }
}
