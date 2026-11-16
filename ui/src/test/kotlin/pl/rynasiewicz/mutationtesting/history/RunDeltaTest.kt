package pl.rynasiewicz.mutationtesting.history

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.MutantStatus

class RunDeltaTest {
    private fun entry(
        runId: String,
        vararg statuses: Pair<String, MutantStatus>,
        target: String? = "lib",
        sampled: Boolean = false,
        subset: Boolean = false,
        audit: Boolean = false,
        narrowed: Boolean? = null,
    ) = HistoryEntry(
        runId = runId, target = target, sampled = sampled, subset = subset, audit = audit, narrowed = narrowed,
        stableIds = true, statuses = mapOf(*statuses),
    )

    private val killed = MutantStatus.Killed
    private val survived = MutantStatus.Survived

    @Test
    fun `no change gives no delta text`() {
        val delta = RunDelta.between(entry("1", "a" to killed), entry("2", "a" to killed))
        assertNull(delta!!.text)
    }

    @Test
    fun `one newly survived reads singular and several read plural counts`() {
        val one = RunDelta.between(entry("1", "a" to killed), entry("2", "a" to survived))!!
        assertEquals("1 newly survived", one.text)
        val many = RunDelta.between(entry("1", "a" to killed, "b" to killed), entry("2", "a" to survived, "b" to survived))!!
        assertEquals("2 newly survived", many.text)
    }

    @Test
    fun `newly killed is reported beside newly survived`() {
        val delta = RunDelta.between(entry("1", "a" to killed, "b" to survived), entry("2", "a" to survived, "b" to killed))!!
        assertEquals("1 newly survived · 1 newly killed", delta.text)
        assertEquals(setOf("a"), delta.newlySurvivedKeys)
    }

    @Test
    fun `a missing previous run gives no delta`() {
        assertNull(RunDelta.between(null, entry("2", "a" to survived)))
    }

    @Test
    fun `an audit run on either side gives no delta`() {
        assertNull(RunDelta.between(entry("1", "a" to killed, audit = true), entry("2", "a" to survived)))
        assertNull(RunDelta.between(entry("1", "a" to killed), entry("2", "a" to survived, audit = true)))
    }

    @Test
    fun `a subset or sampled run compares only the mutants present in both and says so`() {
        val older = entry("1", "a" to killed, "b" to killed, subset = true)
        val newer = entry("2", "a" to survived, "c" to survived)
        assertEquals("1 newly survived (overlap only)", RunDelta.between(older, newer)!!.text)
        val sampled = entry("2", "a" to survived, "c" to survived, sampled = true)
        assertEquals("1 newly survived (overlap only)", RunDelta.between(entry("1", "a" to killed), sampled)!!.text)
    }

    @Test
    fun `a user-narrowed run on either side gives no delta because fewer tests survive more mutants`() {
        assertNull(RunDelta.between(entry("1", "a" to killed), entry("2", "a" to survived, narrowed = true)))
        assertNull(RunDelta.between(entry("1", "a" to survived, narrowed = true), entry("2", "a" to killed)))
    }

    @Test
    fun `previous is the next older stored run for the same target, audit runs aside`() {
        val newest = entry("3", "a" to survived)
        val audit = entry("2", "a" to killed, audit = true)
        val other = entry("2b", "a" to killed, target = "other")
        val older = entry("1", "a" to killed)
        assertEquals(older, RunDelta.previous(listOf(newest, audit, other, older), newest))
        assertNull(RunDelta.previous(listOf(newest), newest))
    }
}
