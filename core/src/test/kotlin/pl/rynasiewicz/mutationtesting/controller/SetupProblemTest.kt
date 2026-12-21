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

    @Test
    fun `banner lines name the workspace and folder only when asked`() {
        val p = SetupProblem.parse(listOf(line))!!
        assertEquals(
            listOf(
                "Mutation testing can't start: StrykerJS is installed but incomplete (missing semver)",
                "Cannot resolve 'semver' from node_modules/@stryker-mutator/core",
                "Reinstall dependencies: pnpm install",
            ),
            p.bannerLines(),
        )
        val named = p.bannerLines("web", "web/", SetupProblem.CHECKING)
        assertEquals("Mutation testing can't start in \"web\": StrykerJS is installed but incomplete (missing semver)", named.first())
        assertEquals("Reinstall dependencies in web/: pnpm install", named[2])
        assertEquals("Checking…", named.last())
        assertEquals("Checked again: still missing semver", SetupProblem.stillBroken("semver"))
    }
}
