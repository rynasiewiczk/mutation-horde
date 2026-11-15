package pl.rynasiewicz.mutationtesting.config

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.components.ActionLink
import java.awt.Component
import java.awt.Container
import java.awt.event.ActionEvent
import java.awt.event.MouseEvent
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JLabel
import javax.swing.KeyStroke
import javax.swing.text.JTextComponent

class ConfigOverviewViewTest : BasePlatformTestCase() {
    private lateinit var root: Path
    private val opened = mutableListOf<Path>()
    private val located = mutableListOf<FileLocation>()
    private val viewed = mutableListOf<Pair<String, String>>()
    private var wizard = 0
    private var changed = 0
    private val stored = mutableMapOf<String, Boolean>()

    override fun setUp() {
        super.setUp()
        root = Files.createTempDirectory("overview-view")
        opened.clear()
        located.clear()
        viewed.clear()
        wizard = 0
        changed = 0
        stored.clear()
    }

    private fun write(name: String, text: String) = Files.writeString(root.resolve(name), text.replace('\'', '"'))

    private fun committed(workspaces: Int, extra: String = "") = write(
        ConfigFiles.COMMITTED,
        "{'configVersion': 1, 'protocolVersion': 1, 'workspaces': [" +
            (0 until workspaces).joinToString(",") { "{'name': 'w$it', 'root': 'r$it', 'adapter': {'run': ['bash', 'run.sh']}$extra}" } + "]}",
    )

    private fun load() = ConfigLoader.load(root, emptyList())

    private fun view(model: OverviewModel = ConfigOverview.model(load(), null, root)): ConfigOverviewView {
        val store = object : CollapseStore {
            override fun get(key: String) = stored[key]

            override fun set(key: String, expanded: Boolean) {
                stored[key] = expanded
            }
        }
        val actions = OverviewActions({ opened.add(it) }, { located.add(it) }, { wizard++ }, { changed++ }, { title, text -> viewed.add(title to text) })
        return ConfigOverviewView(model, root, actions, store)
    }

    private fun all(component: Component): List<Component> =
        listOf(component) + ((component as? Container)?.components?.flatMap(::all) ?: emptyList())

    private fun texts(view: ConfigOverviewView) = all(view.component).mapNotNull {
        when (it) {
            is JLabel -> it.text
            is JTextComponent -> it.text
            is ActionLink -> it.text
            else -> null
        }
    }

    private fun links(view: ConfigOverviewView) = all(view.component).filterIsInstance<ActionLink>()

    fun `test one workspace is expanded`() {
        committed(1)
        assertTrue(view().workspaceSections.single().expanded)
    }

    fun `test with two workspaces only the first is expanded`() {
        committed(2)
        assertEquals(listOf(true, false), view().workspaceSections.map { it.expanded })
    }

    fun `test the links open the committed and local files`() {
        committed(1)
        write(ConfigFiles.LOCAL, "{}")
        val v = view()
        links(v).first { it.text == ConfigFiles.COMMITTED }.doClick()
        links(v).first { it.text == ConfigFiles.LOCAL }.doClick()
        assertEquals(listOf(root.resolve(ConfigFiles.COMMITTED), root.resolve(ConfigFiles.LOCAL)), opened)
    }

    fun `test the wizard link invokes the wizard`() {
        committed(1)
        links(view()).first { it.text == ConfigOverviewView.RERUN_WIZARD }.doClick()
        assertEquals(1, wizard)
    }

    fun `test the Advanced group holds the raw table and is collapsed`() {
        committed(1)
        val v = view()
        assertFalse(v.advanced.expanded)
        assertTrue(all(v.component).contains(v.rawTable))
        assertEquals("Source", v.rawTable.getColumnName(2))
        val rows = (ConfigOverview.of(ConfigLoader.load(root, emptyList())) as ConfigOverview.Values).rows
        assertEquals(rows.size, v.rawTable.rowCount)
    }

    fun `test collapsing the first workspace is remembered`() {
        committed(1)
        view().workspaceSections.single().expanded = false
        assertFalse(view().workspaceSections.single().expanded)
    }

    fun `test Enter and double-click open the selected source`() {
        committed(1)
        val v = view()
        val row = (0 until v.rawTable.rowCount).first { v.rawTable.getValueAt(it, 0) == "/configVersion" }
        v.rawTable.setRowSelectionInterval(row, row)
        val name = v.rawTable.inputMap.get(KeyStroke.getKeyStroke("ENTER"))
        v.rawTable.actionMap.get(name).actionPerformed(ActionEvent(v.rawTable, 0, ""))
        assertEquals(1, located.size)
        v.rawTable.mouseListeners.forEach { it.mouseClicked(MouseEvent(v.rawTable, 0, 0, 0, 1, 1, 2, false)) }
        assertEquals(2, located.size)
        assertEquals(root.resolve(ConfigFiles.COMMITTED), located.last().file)
    }

    fun `test the catalogue labels appear in the searchable text`() {
        committed(1)
        val texts = texts(view())
        assertTrue(texts.toString(), "High score threshold:" in texts)
        assertTrue(texts.toString(), "Workspace name:" in texts)
    }

    fun `test values are formatted`() {
        committed(1)
        assertTrue(texts(view()).toString(), "bash run.sh" in texts(view()))
    }

    fun `test no config UI file hardcodes a color`() {
        val dir = Path.of("src/main/kotlin/pl/rynasiewicz/mutationtesting/config")
        val offenders = Files.list(dir).use { files ->
            files.filter { it.toString().endsWith(".kt") }.filter { "java.awt.Color(" in Files.readString(it) }.toList()
        }
        assertEquals(emptyList<Path>(), offenders)
    }

    fun `test every link is reachable by Tab`() {
        committed(1)
        assertTrue(links(view()).all { it.isFocusable })
    }

    fun `test with no local file the link creates it`() {
        committed(1)
        links(view()).first { it.text == ConfigOverviewView.CREATE_LOCAL }.doClick()
        assertEquals("{}", Files.readString(root.resolve(ConfigFiles.LOCAL)).trim())
        assertEquals(1, changed)
        assertEquals(listOf(root.resolve(ConfigFiles.LOCAL)), opened)
    }

    fun `test a broken file shows the banner with the count and first message`() {
        committed(1)
        write(ConfigFiles.LOCAL, "{ 'workspaces': [")
        val v = view()
        assertTrue(v.bannerText.toString(), v.bannerText!!.startsWith("Config file has 1 error: "))
        v.goToFirstError()
        assertEquals(1, located.size)
        assertEquals(root.resolve(ConfigFiles.LOCAL), located.single().file)
        assertTrue(located.single().line >= 1)
    }

    fun `test errors keep the last good values visible`() {
        committed(1)
        val good = ConfigOverview.model(load(), null, root)
        write(ConfigFiles.LOCAL, "{ 'workspaces': [")
        val v = view(ConfigOverview.model(load(), good, root))
        assertNotNull(v.bannerText)
        assertTrue(texts(v).toString(), "w0 (r0)" in texts(v))
    }

    fun `test a committed row's source is a link that navigates`() {
        committed(1)
        val link = links(view()).first { it.text.startsWith("${ConfigFiles.COMMITTED}:") }
        link.doClick()
        assertEquals(root.resolve(ConfigFiles.COMMITTED), located.last().file)
    }

    fun `test a built-in row is plain text and its tooltip names the layer order`() {
        committed(1)
        val v = view()
        val label = all(v.component).filterIsInstance<JLabel>().first { it.text == "built-in default" }
        assertTrue(label.toolTipText, label.toolTipText.contains(ConfigOverviewView.LAYER_ORDER))
        assertEquals("defaults → committed → local → run configuration", ConfigOverviewView.LAYER_ORDER)
        assertTrue(links(v).none { it.text == "built-in default" })
    }

    fun `test View on a prompt opens the full text`() {
        committed(1, ", 'prompts': {'p': 'first line\\nsecond line'}")
        val v = view()
        assertTrue(texts(v).toString(), "first line…" in texts(v))
        links(v).first { it.text == ConfigOverviewView.VIEW_PROMPT }.doClick()
        assertEquals("first line\nsecond line", viewed.single().second)
    }

    fun `test with no config file the page offers the wizard and shows no banner`() {
        val v = view()
        assertNull(v.bannerText)
        assertTrue(links(v).any { it.text == ConfigOverviewView.RUN_WIZARD })
        assertTrue(links(v).none { it.text == ConfigFiles.COMMITTED })
        assertTrue(texts(v).toString(), texts(v).any { it.contains("No mutation config") })
    }
}
