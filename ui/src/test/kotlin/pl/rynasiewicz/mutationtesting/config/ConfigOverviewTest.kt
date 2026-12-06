package pl.rynasiewicz.mutationtesting.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ConfigOverviewTest {
    @TempDir
    lateinit var root: Path

    private val committed get() = root.resolve(ConfigFiles.COMMITTED)
    private val local get() = root.resolve(ConfigFiles.LOCAL)

    private fun write(path: Path, text: String) = Files.writeString(path, text.trimIndent().replace('\'', '"'))

    private fun overview() = ConfigOverview.of(ConfigLoader.load(root, extraLayers = emptyList()))

    private fun rows() = (overview() as ConfigOverview.Values).rows.associateBy { it.pointer }

    private fun writeBoth() {
        write(
            committed,
            """
            {
              'configVersion': 1,
              'protocolVersion': 1,
              'workspaces': [{
                'name': 'app',
                'root': 'mobile/app',
                'adapter': {
                  'run': ['bash', 'run.sh'],
                  'windows': { 'env': { 'BASH': '${'$'}{env:GIT_BASH}' } }
                },
                'defaults': { 'sample': 30, 'timeout': 120 }
              }]
            }
            """,
        )
        write(
            local,
            """
            {
              'workspaces': [{
                'name': 'app',
                'defaults': { 'timeout': 60 }
              }]
            }
            """,
        )
    }

    @Test
    fun `each leaf shows the layer that set it and where`() {
        writeBoth()
        val rows = rows()
        val sample = rows.getValue("/workspaces/0/defaults/sample")
        assertEquals("30", sample.value)
        assertEquals(LayerSource.COMMITTED, sample.source)
        assertEquals(FileLocation(committed, 11, 29), sample.location)
        val killed = rows.getValue("/workspaces/0/results/statusMap/Killed")
        assertEquals(LayerSource.DEFAULTS, killed.source)
        assertNull(killed.location)
    }

    @Test
    fun `a value set in two layers shows the winning one`() {
        writeBoth()
        val timeout = rows().getValue("/workspaces/0/defaults/timeout")
        assertEquals("60", timeout.value)
        assertEquals(LayerSource.LOCAL, timeout.source)
        assertEquals(local, timeout.location!!.file)
        assertEquals(4, timeout.location!!.line)
    }

    @Test
    fun `an argv is one row`() {
        writeBoth()
        assertEquals("[\"bash\",\"run.sh\"]", rows().getValue("/workspaces/0/adapter/run").value)
    }

    @Test
    fun `values from an OS override say so`() {
        writeBoth()
        val rows = rows()
        assertEquals(Os.WINDOWS, rows.getValue("/workspaces/0/adapter/windows/env/BASH").osOverride)
        assertNull(rows.getValue("/workspaces/0/adapter/run").osOverride)
    }

    @Test
    fun `env references are shown unexpanded`() {
        writeBoth()
        assertEquals("\"\${env:GIT_BASH}\"", rows().getValue("/workspaces/0/adapter/windows/env/BASH").value)
    }

    @Test
    fun `labels name the layer and the line`() {
        writeBoth()
        val rows = rows()
        assertEquals(".mutation-controller.local.json:4", rows.getValue("/workspaces/0/defaults/timeout").sourceLabel)
        assertEquals("built-in default", rows.getValue("/workspaces/0/results/statusMap/Killed").sourceLabel)
    }

    @Test
    fun `an invalid config shows its errors instead of values`() {
        write(committed, "{ 'configVersion': 3, 'protocolVersion': 1, 'workspaces': [] }")
        val overview = overview()
        assertTrue(overview is ConfigOverview.Errors)
        assertFalse((overview as ConfigOverview.Errors).errors.isEmpty())
    }

    @Test
    fun `saving a config file reloads the page, other files do not`() {
        assertTrue(ConfigOverview.needsReload(listOf("src/a.kt", ".mutation-controller.local.json")))
        assertTrue(ConfigOverview.needsReload(listOf(".mutation-controller.json")))
        assertFalse(ConfigOverview.needsReload(listOf("build.gradle.kts")))
    }

    @Test
    fun `the page is never modified`() {
        val page = ConfigOverviewConfigurable(load = { ConfigLoader.load(root, emptyList()) })
        assertFalse(page.isModified)
    }

    private fun row(pointer: String, value: String = "1") = ConfigOverview.Row(pointer, value, LayerSource.COMMITTED, null, null)

    private fun nameAndRoot(i: Int, name: String, root: String) =
        listOf(row("/workspaces/$i/name", "\"$name\""), row("/workspaces/$i/root", "\"$root\""))

    private fun model(rows: List<ConfigOverview.Row>, project: Path? = null) = OverviewModel.of(rows, project)

    private fun shownPointers(capabilities: String) = model(
        listOf(row("/workspaces/0/baselineRuns", "3"), row("/workspaces/0/adapter/capabilities", capabilities), row("/workspaces/0/name", "'app'".replace('\'', '"'))),
    ).workspaces.single().groups.flatMap { it.rows }.map { it.row.pointer }

    @Test
    fun `the unmutated test runs setting is hidden for an adapter without the baselineRuns capability`() {
        assertFalse("/workspaces/0/baselineRuns" in shownPointers("""["fileTarget"]"""))
        assertTrue("/workspaces/0/baselineRuns" in shownPointers("""["fileTarget","baselineRuns"]"""))
    }

    @Test
    fun `rows are grouped per workspace, titled by name and root`() {
        val m = model(nameAndRoot(0, "app", "mobile/app") + nameAndRoot(1, "pkg", "mobile/pkg") + row("/workspaces/1/defaults/timeout"))
        assertEquals(listOf("app (mobile/app)", "pkg (mobile/pkg)"), m.workspaces.map { it.title })
        val pkgRuns = m.workspaces[1].groups.first { it.group == ConfigGroup.RUN_DEFAULTS }
        assertEquals(listOf("/workspaces/1/defaults/timeout"), pkgRuns.rows.map { it.row.pointer })
        assertTrue(m.workspaces[0].groups.none { it.group == ConfigGroup.RUN_DEFAULTS })
    }

    @Test
    fun `groups and rows follow the catalogue order`() {
        val m = model(
            nameAndRoot(0, "a", "r") +
                listOf(
                    row("/workspaces/0/prompts/x"),
                    row("/workspaces/0/adapter/run"),
                    row("/workspaces/0/defaults/sample"),
                    row("/workspaces/0/defaults/timeout"),
                ),
        )
        val groups = m.workspaces.single().groups
        assertEquals(
            listOf(ConfigGroup.RUN_DEFAULTS, ConfigGroup.FILES, ConfigGroup.MUTATION_TOOL, ConfigGroup.AI_PROMPTS),
            groups.map { it.group },
        )
        assertEquals(
            listOf("/workspaces/0/defaults/timeout", "/workspaces/0/defaults/sample"),
            groups.first().rows.map { it.row.pointer },
        )
    }

    @Test
    fun `global keys sit in Version info`() {
        val m = model(listOf(row("/configVersion"), row("/protocolVersion")))
        assertTrue(m.workspaces.isEmpty())
        val group = m.global.single()
        assertEquals(ConfigGroup.VERSION_INFO, group.group)
        assertEquals(2, group.rows.size)
    }

    @Test
    fun `a leaf without a catalogue entry lands in Advanced only`() {
        val m = model(nameAndRoot(0, "a", "r") + row("/workspaces/0/mystery/key"))
        val groups = m.workspaces.single().groups
        assertEquals(ConfigGroup.ADVANCED, groups.last().group)
        assertEquals(listOf("/workspaces/0/mystery/key"), groups.last().rows.map { it.row.pointer })
        assertNull(groups.last().rows.single().label)
        assertEquals(1, groups.sumOf { g -> g.rows.count { it.row.pointer == "/workspaces/0/mystery/key" } })
    }

    @Test
    fun `the raw rows are the rows of the overview unchanged`() {
        writeBoth()
        val values = overview() as ConfigOverview.Values
        assertEquals(values.rows, OverviewModel.of(values.rows, root).rawRows)
    }

    @Test
    fun `two workspaces with the same name both carry their root`() {
        val m = model(nameAndRoot(0, "app", "a") + nameAndRoot(1, "app", "b"))
        assertEquals(listOf("app (a)", "app (b)"), m.workspaces.map { it.title })
    }

    @Test
    fun `a workspace root is shown relative to the project`() {
        val abs = root.resolve("mobile").resolve("app")
        val m = model(nameAndRoot(0, "app", abs.toString().replace('\\', '/')), project = root)
        assertEquals("app (mobile/app)", m.workspaces.single().title)
    }

    @Test
    fun `errors keep the previous values and add the errors`() {
        writeBoth()
        val good = ConfigOverview.model(ConfigLoader.load(root, emptyList()), previous = null, projectRoot = root)
        write(local, "{ 'workspaces': [")
        val bad = ConfigOverview.model(ConfigLoader.load(root, emptyList()), previous = good, projectRoot = root)
        assertEquals(good.workspaces, bad.workspaces)
        assertFalse(bad.errors.isEmpty())
        assertNull(bad.emptyState)
    }

    @Test
    fun `errors with no previous values give an empty state naming the file`() {
        write(committed, "{ 'configVersion': 1, 'protocolVersion': 1, 'workspaces': [")
        val m = ConfigOverview.model(ConfigLoader.load(root, emptyList()), previous = null, projectRoot = root)
        assertTrue(m.workspaces.isEmpty())
        assertTrue(m.emptyState!!.contains(ConfigFiles.COMMITTED))
    }

    @Test
    fun `a good load replaces the previous values and clears errors`() {
        writeBoth()
        val m = ConfigOverview.model(ConfigLoader.load(root, emptyList()), previous = null, projectRoot = root)
        assertTrue(m.errors.isEmpty())
        assertEquals("app (mobile/app)", m.workspaces.single().title)
    }

    @Test
    fun `no config file is the no-config state, not an error`() {
        val m = ConfigOverview.model(ConfigLoader.load(root, emptyList()), previous = null, projectRoot = root)
        assertTrue(m.noConfig)
        assertTrue(m.errors.isEmpty())
        assertTrue(m.emptyState!!.contains("No mutation config"))
    }

    @Test
    fun `a broken file is an error, not the no-config state`() {
        write(committed, "{ 'configVersion': 1, ")
        val m = ConfigOverview.model(ConfigLoader.load(root, emptyList()), previous = null, projectRoot = root)
        assertFalse(m.noConfig)
        assertFalse(m.errors.isEmpty())
    }
}
