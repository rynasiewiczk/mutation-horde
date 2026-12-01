package pl.rynasiewicz.mutationtesting.decoration

import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.projectView.ViewSettings
import com.intellij.ide.projectView.impl.nodes.PsiDirectoryNode
import com.intellij.ide.projectView.impl.nodes.PsiFileNode
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.controller.Watch
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.RunRecord
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import pl.rynasiewicz.mutationtesting.report.MutationReport
import pl.rynasiewicz.mutationtesting.report.Reconciler
import java.nio.file.Files
import java.nio.file.Path

class DecorationPlatformTest : BasePlatformTestCase() {
    private lateinit var root: Path
    private lateinit var decorations: Decorations
    private val source = "int a() => 1 + 2;\nint b() => 3;\nint c() => 4;\n"

    override fun setUp() {
        super.setUp()
        root = Files.createTempDirectory("mutation-decoration").toRealPath()
        Files.writeString(
            root.resolve(ConfigFiles.COMMITTED),
            """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"app","root":"app",
               "sources":{"include":["lib/**/*.dart"]},"watch":["lib/**"],"storage":{"reports":".reports"},
               "adapter":{"run":["x"]}}]}""",
        )
        listOf("app/lib/a.dart", "lib/a.dart").forEach {
            Files.createDirectories(root.resolve(it).parent)
            Files.writeString(root.resolve(it), source)
        }
        val wsRoot = root.resolve("app")
        val report = MutationReport.read(ProtocolFixtures.report("2"))
        HistoryStore(wsRoot.resolve(".reports"), "app", Storage(reportName = "{runId}.json"))
            .record(RunRecord(Reconciler.reconcile(emptyList(), report, false), report, false, true, null, "lib", Watch.fingerprint(wsRoot, listOf("lib/**"))))
        decorations = Decorations({ root }, { true })
    }

    override fun tearDown() {
        try {
            root.toFile().deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    private fun file(rel: String): VirtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve(rel))!!

    private fun decorated(rel: String): String {
        val vf = file(rel)
        val node = if (vf.isDirectory) {
            PsiDirectoryNode(project, PsiManager.getInstance(project).findDirectory(vf)!!, ViewSettings.DEFAULT)
        } else {
            PsiFileNode(project, PsiManager.getInstance(project).findFile(vf)!!, ViewSettings.DEFAULT)
        }
        val data = PresentationData().apply { presentableText = vf.name }
        MutationScoreDecorator { decorations }.decorate(node, data)
        return data.coloredText.joinToString("") { it.text }
    }

    fun `test the decorator is registered`() {
        assertTrue(com.intellij.openapi.extensions.ExtensionPointName.create<com.intellij.ide.projectView.ProjectViewNodeDecorator>("com.intellij.projectViewNodeDecorator").getExtensions(project).any { it is MutationScoreDecorator })
    }

    fun `test a file and a folder inside the workspace show their score`() {
        assertEquals("a.dart  50.00%", decorated("app/lib/a.dart"))
        assertEquals("lib  50.00%", decorated("app/lib"))
    }

    fun `test a file outside every workspace is not decorated`() {
        assertEquals("", decorated("lib/a.dart"))
        assertTrue(decorations.highlights(file("lib/a.dart"), source, source.toByteArray()).isEmpty())
    }

    fun `test an untrusted project decorates nothing`() {
        decorations = Decorations({ root }, { false })
        assertEquals("", decorated("app/lib/a.dart"))
    }

    fun `test the survivor in a workspace file is highlighted until its content changes`() {
        val vf = file("app/lib/a.dart")
        assertEquals(1, decorations.highlights(vf, source, source.toByteArray()).size)
        assertTrue(decorations.highlights(vf, "changed", "changed".toByteArray()).isEmpty())
    }

    private fun settle() = repeat(3) {
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun highlighterCount(vf: VirtualFile): Int =
        DocumentMarkupModel.forDocument(FileDocumentManager.getInstance().getDocument(vf)!!, project, true).allHighlighters.size

    private fun paintedCount(vf: VirtualFile): Int {
        SurvivorHighlighter(project, testRootDisposable) { decorations }.paint(vf)
        settle()
        return highlighterCount(vf)
    }

    fun `test VFS changes to files not open in an editor load no document and compute nothing`() {
        var computed = 0
        SurvivorHighlighter(project, testRootDisposable) { computed++; decorations }
        val files = (1..40).map { i ->
            root.resolve("app/lib/mass$i.dart").also { Files.writeString(it, source) }.let { file("app/lib/mass$i.dart") }
        }
        WriteAction.run<Throwable> { files.forEach { it.setBinaryContent("changed".toByteArray()) } }
        settle()
        assertEquals(0, computed)
        assertTrue(files.none { FileDocumentManager.getInstance().getCachedDocument(it) != null })
    }

    fun `test highlights are computed off the EDT`() {
        var onEdt: Boolean? = null
        val vf = file("app/lib/a.dart")
        SurvivorHighlighter(project, testRootDisposable) { onEdt = ApplicationManager.getApplication().isDispatchThread; decorations }.paint(vf)
        settle()
        assertEquals(false, onEdt)
        assertEquals(1, highlighterCount(vf))
    }

    fun `test saving an open file repaints its highlights`() {
        val vf = file("app/lib/a.dart")
        myFixture.openFileInEditor(vf)
        assertEquals(1, paintedCount(vf))
        val document = FileDocumentManager.getInstance().getDocument(vf)!!
        WriteCommandAction.runWriteCommandAction(project) { document.insertString(0, "// edit\n") }
        settle()
        assertEquals(1, highlighterCount(vf))
        WriteAction.run<Throwable> { FileDocumentManager.getInstance().saveDocument(document) }
        settle()
        assertEquals(0, highlighterCount(vf))
    }

    fun `test a saved document is painted`() {
        assertEquals(1, paintedCount(file("app/lib/a.dart")))
    }

    fun `test a document with unsaved edits is not painted`() {
        val vf = file("app/lib/a.dart")
        val document = FileDocumentManager.getInstance().getDocument(vf)!!
        WriteCommandAction.runWriteCommandAction(project) { document.insertString(0, "// edit\n") }
        assertTrue(FileDocumentManager.getInstance().isDocumentUnsaved(document))
        assertEquals(0, paintedCount(vf))
    }

    fun `test painted highlighters are stored on the document`() {
        val vf = file("app/lib/a.dart")
        assertEquals(1, paintedCount(vf))
        val document = FileDocumentManager.getInstance().getDocument(vf)!!
        assertEquals(1, document.getUserData(SurvivorHighlighter.PAINTED)?.size)
    }

    fun `test the highlighter keeps no per-document state of its own`() {
        // Any collection field would pin Documents after their files close and are collected.
        val fields = SurvivorHighlighter::class.java.declaredFields.filterNot { java.lang.reflect.Modifier.isStatic(it.modifiers) }
        assertTrue(fields.map { it.name }.toString(), fields.none { Map::class.java.isAssignableFrom(it.type) || Collection::class.java.isAssignableFrom(it.type) || Document::class.java.isAssignableFrom(it.type) })
    }
}
