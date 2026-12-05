package pl.rynasiewicz.mutationtesting.runconfig

import pl.rynasiewicz.mutationtesting.controller.CaptureOutcome
import pl.rynasiewicz.mutationtesting.controller.StartFailure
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

    @Test
    fun `a listTargets start failure reaches the discovery as a typed value`() {
        val failure = StartFailure("mvnw", "error=2")
        val discovery = WorkspaceDiscovery.discovered(CaptureOutcome.ConfigProblem("could not start mvnw: error=2", failure))
        assertEquals(failure, discovery.startFailure)
        assertEquals(listOf("listTargets: could not start mvnw: error=2"), discovery.problems)
    }

    @Test
    fun `other failures carry no typed start failure`() {
        assertEquals(null, WorkspaceDiscovery.discovered(CaptureOutcome.Failed(1)).startFailure)
        assertEquals(null, WorkspaceDiscovery.discovered(CaptureOutcome.ConfigProblem("bad argv")).startFailure)
    }
}
