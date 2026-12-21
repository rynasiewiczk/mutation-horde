package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SetupProblemTest {
    private val line = "BROKEN_INSTALL: StrykerJS is installed but incomplete (missing semver). Cannot resolve 'semver' from node_modules/@stryker-mutator/core. Fix: pnpm install"

    @Test
    fun `reads the adapter's BROKEN_INSTALL message`() {
        val p = SetupProblem.parse(listOf("noise", line, "StrykerJS failed: Cannot find package 'semver'"))!!
        assertEquals("StrykerJS is installed but incomplete", p.summary)
        assertEquals("semver", p.missing)
        assertEquals("Cannot resolve 'semver' from node_modules/@stryker-mutator/core", p.detail)
        assertEquals(listOf(FixAction("Reinstall dependencies", "pnpm install")), p.fix)
        assertEquals("Mutation testing can't start: StrykerJS is installed but incomplete (missing semver)", p.message)
        assertEquals(true, p.raw.contains("StrykerJS failed"))
    }

    @Test
    fun `reads the message from one multi-line text`() {
        assertEquals("semver", SetupProblem.parse(listOf("$line\nStrykerJS failed: x"))!!.missing)
    }

    @Test
    fun `ordinary failures are not setup problems`() {
        assertNull(SetupProblem.parse(listOf("StrykerJS failed: boom", "describe exited")))
        assertNull(SetupProblem.parse(emptyList()))
    }
}
