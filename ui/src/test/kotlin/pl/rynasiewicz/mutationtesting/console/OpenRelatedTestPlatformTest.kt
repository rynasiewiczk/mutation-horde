package pl.rynasiewicz.mutationtesting.console

import com.fasterxml.jackson.databind.node.ObjectNode
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.testframework.sm.runner.SMTestProxy
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import java.nio.file.Files
import java.nio.file.Path

class OpenRelatedTestPlatformTest : BasePlatformTestCase() {
    private val workspace = Workspace(name = "app", storage = Storage(reports = "runs", reportName = "{runId}.json"))
    private lateinit var dir: Path

    override fun setUp() {
        super.setUp()
        dir = Files.createTempDirectory("related-test")
        Files.createDirectories(dir.resolve("test"))
        Files.writeString(dir.resolve("test/a_test.dart"), "line 1\nline 2\nline 3\n")
    }

    override fun tearDown() {
        try {
            FileEditorManager.getInstance(project).openFiles.forEach(FileEditorManager.getInstance(project)::closeFile)
            dir.toFile().deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    private fun opened(): OpenedReport.Opened {
        val mutant = ProtocolFixtures.mutant("1", 1, "Killed").also { it.set<ObjectNode>("killedBy", ConfigJson.read("""["t1"]""")) }
        val report = ProtocolFixtures.report("2", mutant).also {
            it.set<ObjectNode>("testFiles", ConfigJson.read("""{"test/a_test.dart":{"tests":[{"id":"t1","name":"adds","location":{"start":{"line":3,"column":1}}}]}}"""))
        }
        val file = dir.resolve("report.json").also { Files.writeString(it, report.toString()) }
        return OpenReport.open(file, workspace, dir) as OpenedReport.Opened
    }

    private fun leaf(metainfo: String, finished: Boolean = true) = SMTestProxy("leaf", false, "mutant://lib/a.dart:1:1", metainfo, false).also {
        it.setStarted()
        if (finished) it.setFinished()
    }

    private fun source(): RelatedTestSource {
        val opened = opened()
        return OpenedReportConsoleProperties(project, DefaultRunExecutor.getRunExecutorInstance(), MutantLocator(opened.paths), "r", opened.run, opened.paths)
    }

    fun `test an opened report's finished leaf names its killing test`() {
        assertEquals(listOf(RelatedTest("test/a_test.dart", "adds", 3, killed = true)), OpenRelatedTestAction.tests(source(), leaf("1")))
    }

    fun `test a live console exposes the finished run's tests`() {
        val opened = opened()
        val live = object : RelatedTestSource {
            override var relatedRun: pl.rynasiewicz.mutationtesting.report.ReconciledRun? = opened.run
            override val paths = opened.paths
        }
        assertEquals(1, OpenRelatedTestAction.tests(live, leaf("1")).size)
        live.relatedRun = null
        assertEquals(emptyList<RelatedTest>(), OpenRelatedTestAction.tests(live, leaf("1")))
    }

    fun `test an unfinished leaf, a suite, an unknown id and a deleted file have no test`() {
        val source = source()
        assertEquals(emptyList<RelatedTest>(), OpenRelatedTestAction.tests(source, leaf("1", finished = false)))
        assertEquals(emptyList<RelatedTest>(), OpenRelatedTestAction.tests(source, SMTestProxy("suite", true, null)))
        assertEquals(emptyList<RelatedTest>(), OpenRelatedTestAction.tests(source, leaf("9")))
        Files.delete(dir.resolve("test/a_test.dart"))
        assertEquals(emptyList<RelatedTest>(), OpenRelatedTestAction.tests(source, leaf("1")))
    }

    fun `test opening navigates to the test's line`() {
        val source = source()
        val test = OpenRelatedTestAction.tests(source, leaf("1")).single()
        assertTrue(OpenRelatedTestAction.open(project, source.paths, test))
        val editor = (FileEditorManager.getInstance(project).selectedEditor as TextEditor).editor
        assertEquals("a_test.dart", FileEditorManager.getInstance(project).selectedFiles.single().name)
        assertEquals(2, editor.caretModel.logicalPosition.line)
    }

    fun `test the action is in the test tree's popup menu`() {
        val group = ActionManager.getInstance().getAction("TestTreePopupMenu") as DefaultActionGroup
        assertTrue(group.childActionsOrStubs.any { ActionManager.getInstance().getId(it) == "pl.rynasiewicz.mutationtesting.OpenRelatedTest" })
    }
}
