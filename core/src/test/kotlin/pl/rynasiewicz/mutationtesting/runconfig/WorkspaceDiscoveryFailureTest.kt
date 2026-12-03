package pl.rynasiewicz.mutationtesting.runconfig

import pl.rynasiewicz.mutationtesting.controller.CaptureOutcome
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

class WorkspaceDiscoveryFailureTest {
    @Test
    fun `a failed listTargets says so and points at the adapter build`() {
        val text = WorkspaceDiscovery.failure(CaptureOutcome.Failed(1))
        assertTrue("exit 1" in text && "built" in text, text)
    }

    @Test
    fun `a timeout and a config problem each get their own text`() {
        assertEquals("listTargets timed out", WorkspaceDiscovery.failure(CaptureOutcome.TimedOut()))
        assertEquals("listTargets: bad argv", WorkspaceDiscovery.failure(CaptureOutcome.ConfigProblem("bad argv")))
    }
}
