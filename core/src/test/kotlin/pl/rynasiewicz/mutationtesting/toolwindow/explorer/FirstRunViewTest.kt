package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.ConfigVersionGuard
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.FileLocation
import pl.rynasiewicz.mutationtesting.config.LocatedError
import pl.rynasiewicz.mutationtesting.controller.StartFailure
import pl.rynasiewicz.mutationtesting.run.ExecutionPolicy
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.FirstRunView.Config
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.FirstRunView.Listing
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.FirstRunView.State
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.FirstRunView.Target
import pl.rynasiewicz.mutationtesting.toolwindow.explorer.FirstRunView.Targets
import java.nio.file.Path

class FirstRunViewTest {
    @TempDir
    lateinit var project: Path

    private val newer = "f has configVersion 9, newer than the ${ConfigVersionGuard.CURRENT} this plugin writes; update the plugin."
    private fun err(message: String = "x") = LocatedError("/a", message, null)
    private val noConfig get() = listOf(err("${ConfigLoader.NO_CONFIG} /p"))
    private val openConfigTop get() = Target.OpenConfig(FileLocation(project.resolve(ConfigFiles.COMMITTED), 1, 1))
    private val found = Listing(emptyList(), null, anyTarget = true, workspace = "app")

    private fun inputs(
        trusted: Boolean = true,
        errors: List<LocatedError> = emptyList(),
        refusal: String? = null,
        listing: Listing? = found,
        runs: Boolean = true,
        rootsEmpty: Boolean = false,
        searching: Boolean = false,
    ) = FirstRunView.Inputs(project, FirstRunView.Loaded(trusted, errors, refusal, listing, runs), rootsEmpty, searching)

    private fun texts(v: FirstRunView.View) = v.links.map { it.text }
    private fun targets(v: FirstRunView.View) = v.links.map { it.target }

    @Test
    fun `untrusted names the policy headline and offers Trust, Learn more and Check Setup`() {
        val v = FirstRunView.of(inputs(trusted = false, listing = null))!!
        assertEquals(State.UNTRUSTED, v.state)
        assertEquals(ExecutionPolicy.EXPLORER_HEADLINE, v.text)
        assertEquals(listOf("Trust Project...", "Learn more", "Check Setup"), texts(v))
        assertEquals(listOf(Target.Trust, Target.Browse(FirstRunView.LEARN_MORE_URL), Target.CheckSetup), targets(v))
    }

    @Test
    fun `untrusted and no config offers the wizard and Learn more`() {
        val v = FirstRunView.of(inputs(trusted = false, errors = noConfig, listing = null))!!
        assertEquals(State.UNTRUSTED_NO_CONFIG, v.state)
        assertEquals(listOf("Set Up Mutation Testing...", "Learn more"), texts(v))
        assertEquals(Target.Wizard, v.links.first().target)
    }

    @Test
    fun `no config offers the wizard and Learn more`() {
        val v = FirstRunView.of(inputs(errors = noConfig, listing = null))!!
        assertEquals(State.NO_CONFIG, v.state)
        assertEquals("No mutation testing configuration", v.text)
        assertEquals(listOf("Set Up Mutation Testing...", "Learn more"), texts(v))
        assertEquals(Target.Wizard, v.links.first().target)
    }

    @Test
    fun `config errors are counted and offer Open Config at the first problem and the wizard on the existing file`() {
        val at = FileLocation(project.resolve(ConfigFiles.COMMITTED), 3, 1)
        val v = FirstRunView.of(inputs(errors = listOf(LocatedError("/a", "x", FileLocation(at.file, 9, 1)), LocatedError("/b", "y", at)), refusal = "f is not valid JSON", listing = null))!!
        assertEquals(State.CONFIG_ERRORS, v.state)
        assertEquals("The config has 2 errors", v.text)
        assertEquals(listOf("Open Config", "Re-run Setup Wizard..."), texts(v))
        assertEquals(listOf(Target.OpenConfig(at), Target.Wizard), targets(v))
    }

    @Test
    fun `the error count wording is shared and pluralised`() {
        assertEquals("The config has 0 errors", FirstRunView.errorSummary(0))
        assertEquals("The config has 1 error", FirstRunView.errorSummary(1))
        assertEquals("The config has 3 errors", FirstRunView.errorSummary(3))
    }

    @Test
    fun `one config error is singular`() {
        assertEquals("The config has 1 error", FirstRunView.of(inputs(errors = listOf(err()), listing = null))!!.text)
    }

    @Test
    fun `a newer config is not an error and says it needs a newer plugin version`() {
        val v = FirstRunView.of(inputs(errors = listOf(err()), refusal = newer, listing = null))!!
        assertEquals(State.NEWER_CONFIG, v.state)
        assertEquals("This config needs a newer plugin version", v.text)
        assertEquals(listOf("Check for Updates...", "Open Config"), texts(v))
        assertEquals(Target.CheckUpdates, v.links.first().target)
        assertEquals(openConfigTop, v.links.last().target)
    }

    @Test
    fun `a version refusal without config errors is ignored`() {
        assertNull(FirstRunView.of(inputs(refusal = newer)))
        assertEquals(Config.Ok, FirstRunView.config(emptyList(), newer))
    }

    @Test
    fun `config classes`() {
        assertEquals(Config.Ok, FirstRunView.config(emptyList(), null))
        assertEquals(Config.Absent, FirstRunView.config(noConfig, newer))
        assertEquals(Config.Newer, FirstRunView.config(listOf(err()), newer))
        assertEquals(Config.Errors(2), FirstRunView.config(listOf(err(), err("y")), "f is not valid JSON"))
        assertEquals(Config.Errors(1), FirstRunView.config(listOf(err()), null))
    }

    @Test
    fun `an executable that cannot start names it and links Show Output through the run window`() {
        val listing = Listing(listOf("listTargets: could not start mvnw -q: error=2"), StartFailure("mvnw", "error=2"), false, "app")
        val v = FirstRunView.of(inputs(listing = listing))!!
        assertEquals(State.EXECUTABLE_NOT_FOUND, v.state)
        assertEquals("Can't start `mvnw`: not found", v.text)
        assertEquals(listOf("Open Config", "Show Output", "Check Setup"), texts(v))
        assertEquals(listOf(Target.ShowRunOutput, Target.CheckSetup), targets(v).drop(1))
        assertEquals(openConfigTop, v.links.first().target)
    }

    @Test
    fun `a program path with spaces is reported whole`() {
        val listing = Listing(listOf("x"), StartFailure("C:/Program Files/tool/run.exe", "error=2"), false, "app")
        assertEquals(Targets.ExecutableNotFound("C:/Program Files/tool/run.exe"), FirstRunView.targets(listing))
    }

    @Test
    fun `problem text alone never classifies a start failure`() {
        val listing = Listing(listOf("listTargets: could not start mvnw -q: error=2"), null, false, "app")
        assertEquals(Targets.ListTargetsFailed, FirstRunView.targets(listing))
    }

    @Test
    fun `a failed listTargets offers output and the setup check`() {
        val v = FirstRunView.of(inputs(listing = Listing(listOf("listTargets failed (exit 1)"), null, false, "app")))!!
        assertEquals(State.LIST_TARGETS_FAILED, v.state)
        assertEquals("Listing targets failed", v.text)
        assertEquals(listOf("Open Config", "Show Output", "Check Setup"), texts(v))
        assertEquals(openConfigTop, v.links.first().target)
    }

    @Test
    fun `zero targets names the workspace`() {
        val v = FirstRunView.of(inputs(listing = Listing(emptyList(), null, false, "app")))!!
        assertEquals(State.NO_TARGETS, v.state)
        assertEquals("No targets found in app", v.text)
    }

    @Test
    fun `zero targets with no workspace name does not end in a dangling in`() {
        val v = FirstRunView.of(inputs(listing = Listing(emptyList(), null, false, null)))!!
        assertEquals("No targets found", v.text)
    }

    @Test
    fun `trusted with a config but no listing yet shows no runs or the tree`() {
        val none = FirstRunView.of(inputs(listing = null, runs = false, rootsEmpty = true))!!
        assertEquals(State.READY_NO_RUNS, none.state)
        assertNull(FirstRunView.of(inputs(listing = null, runs = true)))
    }

    @Test
    fun `target classes`() {
        assertEquals(Targets.NotListed, FirstRunView.targets(null))
        assertEquals(Targets.Zero(""), FirstRunView.targets(Listing(emptyList(), null, false, null)))
        assertEquals(Targets.Found, FirstRunView.targets(found))
    }

    @Test
    fun `ready with no runs and no rows offers the run link`() {
        val v = FirstRunView.of(inputs(runs = false, rootsEmpty = true))!!
        assertEquals(State.READY_NO_RUNS, v.state)
        assertEquals("No runs yet", v.text)
        assertEquals(listOf(Target.Run), targets(v))
    }

    @Test
    fun `ready with no runs but rows in the tree shows the tree`() {
        assertNull(FirstRunView.of(inputs(runs = false, rootsEmpty = false)))
    }

    @Test
    fun `ready with runs has a tree and no empty state`() {
        assertNull(FirstRunView.of(inputs()))
        assertEquals(State.READY, FirstRunView.state(true, Config.Ok, Targets.Found, true))
    }

    @Test
    fun `a typed search keeps the tree's own empty text in every state`() {
        listOf(
            inputs(trusted = false, listing = null, searching = true),
            inputs(errors = noConfig, listing = null, searching = true),
            inputs(runs = false, rootsEmpty = true, searching = true),
        ).forEach { assertNull(FirstRunView.of(it)) }
    }

    @Test
    fun `every state except ready has a view`() {
        State.entries.filter { it != State.READY }.forEach {
            assertEquals(false, FirstRunView.view(it, Config.Ok, Targets.Found, project, emptyList()) == null, "$it")
        }
        assertNull(FirstRunView.view(State.READY, Config.Ok, Targets.Found, project, emptyList()))
    }

    @Test
    fun `targets are listed only with a config and trust`() {
        assertTrue(FirstRunView.listsTargets(trusted = true, hasConfig = true))
        assertEquals(false, FirstRunView.listsTargets(trusted = false, hasConfig = true))
        assertEquals(false, FirstRunView.listsTargets(trusted = true, hasConfig = false))
        assertEquals(false, FirstRunView.listsTargets(trusted = false, hasConfig = false))
    }

    @Test
    fun `untrusted wins over every other state and hides the listing`() {
        assertEquals(State.UNTRUSTED, FirstRunView.state(false, Config.Errors(3), Targets.Zero("a"), false))
        assertEquals(State.UNTRUSTED, FirstRunView.state(false, Config.Newer, Targets.NotListed, true))
    }

    @Test
    fun `wrap breaks long text after spaces and path separators within the limit`() {
        assertEquals(listOf("No config in", "C:\\Users\\", "alice\\Project"), FirstRunView.wrap("No config in C:\\Users\\alice\\Project", 14))
        assertEquals(listOf("abcd", "ef"), FirstRunView.wrap("abcdef", 4))
        assertEquals(listOf("short"), FirstRunView.wrap("short", 40))
        assertEquals(emptyList<String>(), FirstRunView.wrap("  ", 4))
        assertEquals(listOf("/abcd", "ef"), FirstRunView.wrap("/abcdef", 5))
        assertEquals(listOf("/abc", "def"), FirstRunView.wrap("/abcdef", 4))
    }
}
