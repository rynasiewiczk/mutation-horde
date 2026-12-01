package pl.rynasiewicz.mutationtesting.console

import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Concurrency
import pl.rynasiewicz.mutationtesting.config.EventChannel
import pl.rynasiewicz.mutationtesting.config.SourceFiles
import pl.rynasiewicz.mutationtesting.config.Timeouts
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.AdapterProcess
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.FakeNode
import pl.rynasiewicz.mutationtesting.controller.ProcNode
import pl.rynasiewicz.mutationtesting.controller.ProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.ProtectedFiles
import pl.rynasiewicz.mutationtesting.controller.RunContext
import pl.rynasiewicz.mutationtesting.controller.RunObserver
import pl.rynasiewicz.mutationtesting.controller.AdapterEvent
import pl.rynasiewicz.mutationtesting.controller.RunSlots
import pl.rynasiewicz.mutationtesting.discovery.DefaultDiscovery
import pl.rynasiewicz.mutationtesting.report.ReportPaths
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

class ConsoleWiringPlatformTest : BasePlatformTestCase() {
    private lateinit var root: Path
    private lateinit var target: Path

    override fun setUp() {
        super.setUp()
        root = Files.createTempDirectory("mutation-console").toRealPath()
        target = root.resolve("lib/dir with space/a.dart")
        Files.createDirectories(target.parent)
        Files.writeString(target, "int a() => 1 + 2;\nint b() => 3;\n")
    }

    override fun tearDown() {
        try {
            root.toFile().deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    private fun locate(url: String, reportRoot: String? = null) =
        MutantLocator(ReportPaths(root, reportRoot)).getLocation(MutantUrl.PROTOCOL, url.removePrefix(MutantUrl.SCHEME), project, GlobalSearchScope.allScope(project))

    private fun offsetOf(url: String, reportRoot: String? = null) = (locate(url, reportRoot).single() as MutantLocator.OffsetLocation).offset

    fun `test a mutant url opens the file at line and column`() {
        // Line 2 starts at offset 18; column 12 is offset 29.
        assertEquals(29, offsetOf("mutant://lib/dir with space/a.dart:2:12"))
        val descriptor = locate("mutant://lib/dir with space/a.dart:2:12").single().openFileDescriptor!!
        assertEquals(target, descriptor.file.toNioPath())
        assertEquals(29, descriptor.offset)
    }

    fun `test the key is rebased on reportRoot`() {
        assertEquals(29, offsetOf("mutant://dir with space/a.dart:2:12", reportRoot = "lib"))
    }

    fun `test a key with forward slashes resolves to the same file on any os`() {
        val vf = locate("mutant://lib/dir with space/a.dart").single().virtualFile!!
        assertEquals(LocalFileSystem.getInstance().findFileByNioFile(target), vf)
    }

    fun `test a deleted file or an out-of-range line navigates nowhere`() {
        assertEmpty(locate("mutant://lib/gone.dart:1:1"))
        assertEmpty(locate("mutant://lib/dir with space/a.dart:99:1"))
        assertEmpty(locate("mutant://lib/dir with space/a.dart:0:1"))
        assertEmpty(locate("mutant://../outside.dart:1:1"))
        assertEmpty(locate("other://lib/dir with space/a.dart:1:1"))
    }

    fun `test every console write is whole lines`() {
        val events = listOf(
            SmEvent.TestCount(1),
            SmEvent.SuiteStarted("f:a", "0", "a", "mutant://a"),
            SmEvent.TestStarted("m:1", "f:a", "n", "mutant://a:1:1", "1"),
            SmEvent.TestFinished("m:1", "n", pl.rynasiewicz.mutationtesting.config.Display.FAILED, "Survived", "Status: Survived\n"),
            SmEvent.Output("partial adapter line"),
            SmEvent.RootLabel("partial"),
        )
        val lines = events.flatMap(ServiceMessages::lines)
        assertTrue(lines.all { it.endsWith("\n") && it.dropLast(1).none { c -> c == '\n' } })
        assertTrue(lines.filter { it.startsWith("##teamcity[") }.size == lines.size - 1)
    }

    fun `test output that looks like a service message stays output`() {
        val line = ServiceMessages.lines(SmEvent.Output("##teamcity[testStarted name='fake']")).single()
        assertFalse(line.startsWith("##teamcity["))
    }

    fun `test a captured save keeps the file's CRLF separators and charset`() {
        Files.write(target, "a\r\nb\r\n".toByteArray(Charsets.ISO_8859_1))
        val vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target)!!
        vf.refresh(false, false)
        vf.charset = Charsets.ISO_8859_1
        var captured: ByteArray? = null
        SaveCapture(project, testRootDisposable, listOf(target)) { _, bytes -> captured = bytes }
        val doc = document()
        WriteAction.run<Throwable> { doc.setText("é\nb\n") }
        FileDocumentManager.getInstance().saveDocument(doc)
        assertEquals("é\r\nb\r\n", String(captured!!, Charsets.ISO_8859_1))
    }

    // --- IDE-backed editor seams ---

    private inner class Launcher(val runExit: Int?, val mutate: Boolean = true) : ProcessLauncher {
        val names = mutableListOf<String>()
        override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess {
            if (argv.first() == "run" && mutate) Files.writeString(target, "MUTATED")
            names += argv.first()
            val exit = if (argv.first() == "run") runExit else 0
            val tree = FakeNode(argv.first())
            return object : AdapterProcess {
                override val stdout: InputStream = ByteArrayInputStream(ByteArray(0))
                override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
                override val tree: ProcNode = tree
                override fun waitFor(timeout: Duration): Boolean {
                    if (exit != null || !tree.alive) return true
                    Thread.sleep(timeout.toMillis().coerceAtMost(POLL))
                    return !tree.alive
                }
                override fun exitCode() = exit ?: KILLED
            }
        }
    }

    private fun workspace(runTimeout: Int? = null) = Workspace(
        name = "app",
        adapter = Adapter(run = listOf("run"), cleanup = listOf("cleanup"), events = EventChannel.STDOUT, eventPrefix = "@@ ", mutatesInPlace = true),
        timeouts = runTimeout?.let { Timeouts(run = it) },
        concurrency = Concurrency(parallelRuns = 1),
    )

    private fun context() = RunContext(root, emptyMap(), { null }, listOf(target), root.resolve("reports/app.journal"))

    private val silent = object : RunObserver {
        override fun event(event: AdapterEvent) = Unit
        override fun output(line: String) = Unit
        override fun warning(message: String) = Unit
    }

    private fun document() = FileDocumentManager.getInstance().getDocument(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target)!!)!!

    fun `test target documents are read-only while locked and writable after`() {
        val lock = DocumentEditorLock()
        lock.lock(listOf(target))
        assertFalse(document().isWritable)
        lock.unlock(listOf(target))
        assertTrue(document().isWritable)
    }

    fun `test targets are writable after a normal end, a crash and a timeout`() {
        val original = Files.readString(target)
        for ((exit, timeout) in listOf(0 to null, 3 to null, null to 1)) {
            val launcher = Launcher(exit)
            CommandRunner(launcher, RunSlots(), DocumentEditorLock()).run(workspace(timeout), context(), silent)
            assertTrue("exit=$exit timeout=$timeout", document().isWritable)
            assertEquals(original, Files.readString(target))
        }
    }

    fun `test a save during the run is captured before the restore and kept as a backup`() {
        val original = Files.readString(target)
        lateinit var runner: CommandRunner
        val disposable = Disposer.newDisposable(testRootDisposable, "save capture")
        SaveCapture(project, disposable, listOf(target)) { path, bytes -> runner.userSaved(path, bytes) }
        val inner = Launcher(runExit = 3)
        val launcher = ProcessLauncher { argv, env, dir ->
            inner.start(argv, env, dir).also {
                if (argv.first() == "run") {
                    LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target)!!.refresh(false, false)
                    val doc = document()
                    WriteAction.run<Throwable> {
                        doc.setReadOnly(false)
                        doc.setText("user edit")
                    }
                    FileDocumentManager.getInstance().saveDocument(doc)
                    doc.setReadOnly(true)
                }
            }
        }
        runner = CommandRunner(launcher, RunSlots(), DocumentEditorLock())
        val result = runner.run(workspace(), context(), silent)
        assertTrue(result.invalid)
        val backups = Files.list(target.parent).use { files -> files.filter { it != target && it.fileName.toString().startsWith("a.dart") }.toList() }
        assertEquals("user edit", Files.readString(backups.single()))
        assertEquals(original, Files.readString(target))
    }

    fun `test Stop cancels the run, restores the snapshot and runs cleanup once`() {
        val original = Files.readAllBytes(target)
        val launcher = Launcher(runExit = null)
        val runner = CommandRunner(launcher, RunSlots(), DocumentEditorLock())
        val handler = MutationProcessHandler { _, cancel -> runner.run(workspace(), context(), silent, cancel) }
        val text = StringBuilder()
        handler.addProcessListener(object : ProcessListener {
            override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
                text.append(event.text)
            }
        })
        handler.startNotify()
        val deadline = System.currentTimeMillis() + WAIT_MS
        while (launcher.names.lastOrNull() != "run" && System.currentTimeMillis() < deadline) PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertEquals("MUTATED", Files.readString(target))
        handler.destroyProcess()
        while (!handler.isProcessTerminated && System.currentTimeMillis() < deadline) PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertTrue(handler.isProcessTerminated)
        assertTrue(original.contentEquals(Files.readAllBytes(target)))
        assertEquals(1, launcher.names.count { it == "cleanup" })
        assertTrue(document().isWritable)
    }

    fun `test Stop restores the sources of an in-place run with no target or a non-path target`() {
        val original = Files.readAllBytes(target)
        val ws = workspace().copy(sources = SourceFiles(include = listOf("lib/**/*.dart")))
        for (id in listOf(null, "package:app/a")) {
            val files = ProtectedFiles.of(root, id) { DefaultDiscovery.sourceFiles(ws, root) }.files
            assertEquals(listOf(target), files)
            val launcher = Launcher(runExit = null)
            val runner = CommandRunner(launcher, RunSlots(), DocumentEditorLock())
            val context = RunContext(root, emptyMap(), { null }, files, root.resolve("reports/app.journal"))
            val handler = MutationProcessHandler { _, cancel -> runner.run(ws, context, silent, cancel) }
            handler.startNotify()
            val deadline = System.currentTimeMillis() + WAIT_MS
            while (launcher.names.lastOrNull() != "run" && System.currentTimeMillis() < deadline) PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            assertEquals("MUTATED", Files.readString(target))
            handler.destroyProcess()
            while (!handler.isProcessTerminated && System.currentTimeMillis() < deadline) PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            assertTrue("target=$id", original.contentEquals(Files.readAllBytes(target)))
        }
    }

    fun `test a throw on the run thread terminates the handler with a non-zero exit`() {
        val handler = MutationProcessHandler { _, _ -> error("boom") }
        handler.startNotify()
        val deadline = System.currentTimeMillis() + WAIT_MS
        while (!handler.isProcessTerminated && System.currentTimeMillis() < deadline) PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertEquals(1, handler.exitCode)
    }

    private companion object {
        const val KILLED = 137
        const val POLL = 20L
        const val WAIT_MS = 10_000L
    }
}
