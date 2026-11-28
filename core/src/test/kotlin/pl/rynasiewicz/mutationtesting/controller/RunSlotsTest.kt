package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RunSlotsTest {
    @Test
    fun `an in-place adapter gets one run per workspace whatever parallelRuns says`() {
        val slots = RunSlots()
        val first = slots.acquire("app", exclusive = true, parallelRuns = 4)
        assertNotNull(first)
        assertNull(slots.acquire("app", exclusive = true, parallelRuns = 4))
        first!!.release()
        assertNotNull(slots.acquire("app", exclusive = true, parallelRuns = 4))
    }

    @Test
    fun `an exclusive run refuses every other run of the workspace, and any run in progress refuses it`() {
        val slots = RunSlots()
        val first = slots.acquire("app", exclusive = true, parallelRuns = 4)!!
        assertNull(slots.acquire("app", exclusive = false, parallelRuns = 4))
        assertNotNull(slots.acquire("plugin", exclusive = false, parallelRuns = 4))
        first.release()
        val shared = slots.acquire("app", exclusive = false, parallelRuns = 4)!!
        assertNull(slots.acquire("app", exclusive = true, parallelRuns = 4))
        shared.release()
        assertNotNull(slots.acquire("app", exclusive = true, parallelRuns = 4))
    }

    @Test
    fun `non-in-place runs in different workspaces run concurrently`() {
        val slots = RunSlots()
        assertNotNull(slots.acquire("app", exclusive = false, parallelRuns = 1))
        assertNotNull(slots.acquire("plugin", exclusive = false, parallelRuns = 1))
    }

    @Test
    fun `non-in-place runs stop at parallelRuns`() {
        val slots = RunSlots()
        repeat(2) { assertNotNull(slots.acquire("app", exclusive = false, parallelRuns = 2)) }
        assertNull(slots.acquire("app", exclusive = false, parallelRuns = 2))
    }

    @Test
    fun `releasing twice frees one slot`() {
        val slots = RunSlots()
        val slot = slots.acquire("app", exclusive = false, parallelRuns = 2)!!
        assertNotNull(slots.acquire("app", exclusive = false, parallelRuns = 2))
        slot.release()
        slot.release()
        assertNotNull(slots.acquire("app", exclusive = false, parallelRuns = 2))
        assertNull(slots.acquire("app", exclusive = false, parallelRuns = 2))
    }

    @Test
    fun `isRunning is true only while a slot is held`() {
        val slots = RunSlots()
        assertFalse(slots.isRunning("app"))
        val slot = slots.acquire("app", exclusive = true, parallelRuns = 1)!!
        assertTrue(slots.isRunning("app"))
        assertFalse(slots.isRunning("other"))
        slot.release()
        assertFalse(slots.isRunning("app"))
    }
}
