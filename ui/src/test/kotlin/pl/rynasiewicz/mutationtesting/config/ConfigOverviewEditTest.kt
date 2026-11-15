package pl.rynasiewicz.mutationtesting.config

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBTextField
import pl.rynasiewicz.mutationtesting.MutationTerms
import java.awt.Component
import java.awt.Container
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JLabel
import javax.swing.text.JTextComponent

class ConfigOverviewEditTest : BasePlatformTestCase() {
    private lateinit var root: Path
    private var changed = 0

    /** Reads and writes the real files, like the IDE implementation without documents. */
    private inner class FileIo : LocalOverridesIo {
        override fun readCommitted() = Files.readString(root.resolve(ConfigFiles.COMMITTED))

        override fun readLocal() = root.resolve(ConfigFiles.LOCAL).takeIf(Files::exists)?.let(Files::readString)

        override fun writeLocal(text: String) {
            Files.writeString(root.resolve(ConfigFiles.LOCAL), text)
        }
    }

    override fun setUp() {
        super.setUp()
        root = Files.createTempDirectory("overview-edit")
        changed = 0
    }

    private fun write(name: String, text: String) = Files.writeString(root.resolve(name), text.replace('\'', '"'))

    private fun committed(workspace: String = "{'name': 'app', 'root': 'app', 'adapter': {'run': ['bash', 'run.sh'], 'capabilities': ['mutantTimeout', 'parallelJobs', 'sample']}, 'defaults': {'timeout': 160}}") =
        write(ConfigFiles.COMMITTED, "{'configVersion': 1, 'protocolVersion': 1, 'workspaces': [$workspace]}")

    private fun view(errors: List<LocatedError> = emptyList(), io: LocalOverridesIo = FileIo()): ConfigOverviewView {
        val model = ConfigOverview.model(ConfigLoader.load(root, emptyList()), null, root).copy(errors = errors)
        val actions = OverviewActions({}, {}, {}, { changed++ }, { _, _ -> })
        return ConfigOverviewView(model, root, actions, object : CollapseStore {
            override fun get(key: String): Boolean? = null

            override fun set(key: String, expanded: Boolean) = Unit
        }, io)
    }

    private fun all(component: Component): List<Component> =
        listOf(component) + ((component as? Container)?.components?.flatMap(::all) ?: emptyList())

    private fun inputs(view: ConfigOverviewView) = all(view.component).filterIsInstance<JBTextField>().filter { it !== view.rawTable }

    private fun labels(view: ConfigOverviewView) = all(view.component).mapNotNull {
        when (it) {
            is JLabel -> it.text
            is JTextComponent -> plain(it.text)
            else -> null
        }
    }

    /** Comments render as HTML: drop the markup and the entities. */
    private fun plain(html: String) = html.replace(Regex("(?s)<style.*?</style>"), "").replace(Regex("<[^>]*>"), "")
        .replace("&#39;", "'").replace("&apos;", "'").replace("&amp;", "&").replace(Regex("\\s+"), " ").trim()

    private fun links(view: ConfigOverviewView) = all(view.component).filterIsInstance<ActionLink>()

    private fun reload() = ConfigOverview.of(ConfigLoader.load(root, emptyList())) as ConfigOverview.Values

    fun `test is not modified after load and is modified after an edit`() {
        committed()
        val v = view()
        assertFalse(v.isModified())
        inputs(v)[1].text = "4"
        assertTrue(v.isModified())
    }

    fun `test apply writes the local file and the page reloads from it`() {
        committed()
        val v = view()
        inputs(v)[0].text = "300"
        assertNull(v.apply())
        assertEquals(1, changed)
        val text = Files.readString(root.resolve(ConfigFiles.LOCAL))
        assertEquals(300, ConfigJson.read(text).at("/workspaces/0/defaults/timeout").asInt())
        val row = reload().rows.first { it.pointer == "/workspaces/0/defaults/timeout" }
        assertEquals(LayerSource.LOCAL, row.source)
        assertTrue(row.sourceLabel, row.sourceLabel.startsWith("${ConfigFiles.LOCAL}:"))
    }

    fun `test apply never writes the committed file`() {
        committed()
        val before = Files.readAllBytes(root.resolve(ConfigFiles.COMMITTED))
        val v = view()
        inputs(v)[2].text = "9"
        v.apply()
        assertTrue(before.contentEquals(Files.readAllBytes(root.resolve(ConfigFiles.COMMITTED))))
    }

    fun `test reset restores the fields`() {
        committed()
        val v = view()
        val input = inputs(v)[0]
        input.text = "999"
        v.reset()
        assertEquals("160", input.text)
        assertFalse(v.isModified())
    }

    fun `test the reset link shows only with a local override and removes it on apply`() {
        committed()
        assertTrue(links(view()).none { it.text == ConfigOverviewView.RESET_TO_PROJECT })
        write(ConfigFiles.LOCAL, "{'workspaces': [{'name': 'app', 'defaults': {'timeout': 300}}]}")
        val v = view()
        links(v).single { it.text == ConfigOverviewView.RESET_TO_PROJECT }.doClick()
        assertEquals("160", inputs(v)[0].text)
        assertTrue(v.isModified())
        assertNull(v.apply())
        assertTrue(ConfigJson.read(Files.readString(root.resolve(ConfigFiles.LOCAL))).path("workspaces").isMissingNode)
    }

    fun `test a field is shown only with its capability or a local override`() {
        committed("{'name': 'app', 'root': 'app', 'adapter': {'run': ['bash', 'run.sh']}, 'defaults': {'timeout': 160, 'jobs': 3}}")
        val v = view()
        assertEquals(0, inputs(v).size)
        assertFalse(labels(v).toString(), labels(v).any { it.startsWith(MutationTerms.PARALLEL_JOBS) })
        write(ConfigFiles.LOCAL, "{'workspaces': [{'name': 'app', 'defaults': {'jobs': 2}}]}")
        assertEquals(1, inputs(view()).size)
        assertTrue(labels(view()).toString(), labels(view()).any { it.startsWith(MutationTerms.PARALLEL_JOBS) })
    }

    fun `test applying after Reset to project value leaves no key in the local file`() {
        committed()
        write(ConfigFiles.LOCAL, "{'workspaces': [{'name': 'app', 'defaults': {'timeout': 300}}]}")
        val v = view()
        links(v).single { it.text == ConfigOverviewView.RESET_TO_PROJECT }.doClick()
        assertNull(v.apply())
        assertTrue(ConfigJson.read(Files.readString(root.resolve(ConfigFiles.LOCAL))).path("workspaces").isMissingNode)
    }

    fun `test pending edits are restored into a rebuilt page and a clean page has none`() {
        committed()
        val v = view()
        assertTrue(v.pendingEdits().isEmpty())
        inputs(v)[0].text = "999"
        val pending = v.pendingEdits()
        assertEquals(setOf("app|timeout"), pending.keys)
        val rebuilt = view()
        rebuilt.restore(pending)
        assertEquals("999", inputs(rebuilt)[0].text)
        assertTrue(rebuilt.isModified())
    }

    fun `test after apply the page has no pending edits`() {
        committed()
        val v = view()
        inputs(v)[0].text = "300"
        assertNull(v.apply())
        assertTrue(v.pendingEdits().isEmpty())
        assertFalse(v.isModified())
    }

    fun `test apply with errors writes nothing and says to fix them`() {
        committed()
        val v = view(errors = listOf(LocatedError("/x", "bad", null)))
        assertEquals(ConfigOverviewView.FIX_ERRORS, v.apply())
        assertFalse(Files.exists(root.resolve(ConfigFiles.LOCAL)))
    }

    fun `test a queued reload after dispose does not load`() {
        var loads = 0
        val configurable = ConfigOverviewConfigurable({ loads++; ConfigLoader.load(root, emptyList()) })
        configurable.createComponent()
        val before = loads
        configurable.disposeUIResources()
        configurable.reloadIfLive()
        assertEquals(before, loads)
    }

    fun `test the reset link is disabled while errors show`() {
        committed()
        write(ConfigFiles.LOCAL, "{'workspaces': [{'name': 'app', 'defaults': {'timeout': 300}}]}")
        val broken = listOf(LocatedError("/x", "bad", null))
        assertFalse(links(view(errors = broken)).single { it.text == ConfigOverviewView.RESET_TO_PROJECT }.isEnabled)
    }

    fun `test an unnamed workspace keeps its fields read-only with the comment`() {
        committed()
        val named = ConfigOverview.model(ConfigLoader.load(root, emptyList()), null, root)
        val unnamed = named.copy(workspaces = named.workspaces.map { it.copy(name = null) })
        val v = ConfigOverviewView(unnamed, root, OverviewActions({}, {}, {}, {}, { _, _ -> }), object : CollapseStore {
            override fun get(key: String): Boolean? = null

            override fun set(key: String, expanded: Boolean) = Unit
        }, FileIo())
        assertTrue(inputs(v).isEmpty())
        assertTrue(labels(v).toString(), labels(v).any { LocalOverridesWriter.NEEDS_NAME in it })
    }

    fun `test one group comment names run configuration precedence`() {
        committed()
        val comments = labels(view()).filter { ConfigOverviewView.PRECEDENCE in it }
        assertEquals(comments.toString(), 1, comments.size)
    }

    fun `test the reset link is visible again after reset`() {
        committed()
        write(ConfigFiles.LOCAL, "{'workspaces': [{'name': 'app', 'defaults': {'timeout': 300}}]}")
        val v = view()
        val link = links(v).single { it.text == ConfigOverviewView.RESET_TO_PROJECT }
        link.doClick()
        assertFalse(link.isVisible)
        v.reset()
        assertTrue(link.isVisible)
        assertFalse(v.isModified())
        assertEquals("300", inputs(v)[0].text)
    }

    fun `test a blank field shows the project value as placeholder and a hint says so`() {
        committed()
        val v = view()
        assertEquals("Project value: 160", inputs(v)[0].emptyText.text)
        assertEquals("No project value", inputs(v)[1].emptyText.text)
        assertTrue(labels(v).toString(), labels(v).any { ConfigOverviewView.BLANK_HINT in it })
    }

    fun `test disabled fields say why`() {
        committed()
        assertTrue(labels(view(errors = listOf(LocatedError("", "broken", null)))).any { ConfigOverviewView.FIX_ERRORS in it })
        assertTrue(labels(view()).none { ConfigOverviewView.FIX_ERRORS in it })
    }

    fun `test an invalid value shows the writer message and blocks apply`() {
        committed()
        val v = view()
        inputs(v)[0].text = "0"
        assertTrue(v.apply()!!.contains("whole number"))
        assertFalse(root.resolve(ConfigFiles.LOCAL).toFile().exists())
        assertEquals(0, changed)
    }

    fun `test the fields are disabled while errors are shown`() {
        committed()
        val v = view(errors = listOf(LocatedError("", "broken", null)))
        assertTrue(inputs(v).isNotEmpty())
        assertTrue(inputs(v).none { it.isEnabled })
    }

    fun `test only the three run defaults are editable`() {
        committed()
        assertEquals(3, inputs(view()).size)
    }

    fun `test apply goes through an open document with unsaved changes and Undo reverts it`() {
        committed()
        write(ConfigFiles.LOCAL, "{}")
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve(ConfigFiles.LOCAL))!!
        val editor = FileEditorManager.getInstance(project).openFile(file, true).filterIsInstance<TextEditor>().single()
        val document = FileDocumentManager.getInstance().getDocument(file)!!
        WriteCommandAction.runWriteCommandAction(project) { document.setText("{\n  \"configVersion\": 1\n}\n") }
        val io = DocumentLocalOverridesIo(root, project)
        val v = view(io = io)
        inputs(v)[0].text = "300"
        assertNull(v.apply())
        assertTrue(document.text, document.text.contains("\"configVersion\""))
        assertEquals(300, ConfigJson.read(document.text).at("/workspaces/0/defaults/timeout").asInt())
        val undo = UndoManager.getInstance(project)
        assertTrue(undo.isUndoAvailable(editor))
        undo.undo(editor)
        assertFalse(document.text, document.text.contains("\"timeout\""))
    }
}
