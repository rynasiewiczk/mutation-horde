package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.FirstRunState.Config
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.FirstRunState.Link
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.FirstRunState.Targets

class FirstRunStateTest {
    private fun state(trusted: Boolean = true, config: Config = Config.Ok, targets: Targets = Targets.Found, runs: Boolean = true) =
        FirstRunState.of(trusted, config, targets, runs)

    @Test
    fun `untrusted`() {
        val s = state(trusted = false)
        assertEquals(FirstRunState.UNTRUSTED, s)
        assertEquals(listOf(Link.TRUST, Link.LEARN_MORE, Link.CHECK_SETUP), FirstRunState.view(s)!!.links)
    }

    @Test
    fun `untrusted and no config`() {
        val s = state(trusted = false, config = Config.Absent)
        assertEquals(FirstRunState.UNTRUSTED_NO_CONFIG, s)
        assertEquals(listOf(Link.SET_UP, Link.LEARN_MORE), FirstRunState.view(s)!!.links)
    }

    @Test
    fun `no config offers the wizard and Learn more`() {
        val s = state(config = Config.Absent)
        assertEquals(FirstRunState.NO_CONFIG, s)
        assertEquals(listOf(Link.SET_UP, Link.LEARN_MORE), FirstRunState.view(s)!!.links)
    }

    @Test
    fun `config errors are counted and offer Open Config and the wizard`() {
        val s = state(config = Config.Errors(2))
        assertEquals(FirstRunState.CONFIG_ERRORS, s)
        val v = FirstRunState.view(s, Config.Errors(2))!!
        assertEquals("The config has 2 errors", v.text)
        assertEquals(listOf(Link.OPEN_CONFIG, Link.RERUN_WIZARD), v.links)
    }

    @Test
    fun `a newer config is not an error and says it needs a newer plugin version`() {
        val s = state(config = Config.Newer)
        assertEquals(FirstRunState.NEWER_CONFIG, s)
        val v = FirstRunState.view(s)!!
        assertEquals("This config needs a newer plugin version", v.text)
        assertEquals(listOf(Link.CHECK_UPDATES, Link.OPEN_CONFIG), v.links)
    }

    @Test
    fun `an executable that cannot start names it`() {
        val t = Targets.ExecutableNotFound("mvnw")
        val s = state(targets = t)
        assertEquals(FirstRunState.EXECUTABLE_NOT_FOUND, s)
        val v = FirstRunState.view(s, targets = t)!!
        assertEquals("Can't start `mvnw`: not found", v.text)
        assertEquals(listOf(Link.OPEN_CONFIG, Link.SHOW_OUTPUT, Link.CHECK_SETUP), v.links)
    }

    @Test
    fun `a failed listTargets offers output and the setup check`() {
        val s = state(targets = Targets.ListTargetsFailed)
        assertEquals(FirstRunState.LIST_TARGETS_FAILED, s)
        assertEquals(listOf(Link.OPEN_CONFIG, Link.SHOW_OUTPUT, Link.CHECK_SETUP), FirstRunState.view(s)!!.links)
    }

    @Test
    fun `zero targets names the workspace`() {
        val t = Targets.Zero("app")
        val s = state(targets = t)
        assertEquals(FirstRunState.NO_TARGETS, s)
        assertEquals("No targets found in app", FirstRunState.view(s, targets = t)!!.text)
    }

    @Test
    fun `ready with no runs offers the run link`() {
        val s = state(runs = false)
        assertEquals(FirstRunState.READY_NO_RUNS, s)
        assertEquals(listOf(Link.RUN), FirstRunState.view(s)!!.links)
    }

    @Test
    fun `ready with runs has a tree and no empty state`() {
        assertNull(FirstRunState.view(state()))
    }

    @Test
    fun `every state has a view except ready`() {
        FirstRunState.entries.filter { it != FirstRunState.READY }.forEach { assertEquals(false, FirstRunState.view(it) == null, "$it") }
    }
}
