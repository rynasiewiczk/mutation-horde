package pl.rynasiewicz.mutationtesting.console

import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import java.nio.file.Files
import java.nio.file.Path

class OpenReportPlatformTest : BasePlatformTestCase() {
    private val workspace = Workspace(name = "app", storage = Storage(reports = "runs", reportName = "{runId}.json"))
    private lateinit var dir: Path

    override fun setUp() {
        super.setUp()
        dir = Files.createTempDirectory("open-report")
    }

    override fun tearDown() {
        try {
            dir.toFile().deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    private fun notifications(): MutableList<Notification> = mutableListOf<Notification>().also { list ->
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                list += notification
            }
        })
    }

    fun `test a rejected report notifies and opens no tab`() {
        val file = dir.resolve("bad.json").also { Files.writeString(it, "{}") }
        val notified = notifications()
        var shown = 0
        OpenReportAction.open(project, file, workspace, dir) { shown++ }
        assertEquals(0, shown)
        assertEquals(1, notified.size)
    }

    fun `test an escaping or aliasing key notifies and opens no tab`() {
        listOf("file:///etc/a.dart", "", ".", "LIB/../../a.dart").forEach { key ->
            val tree = ProtocolFixtures.report("2")
            val files = tree["files"] as com.fasterxml.jackson.databind.node.ObjectNode
            files.set<com.fasterxml.jackson.databind.node.ObjectNode>(key, files.remove(ProtocolFixtures.FILE))
            val file = dir.resolve("escape.json").also { Files.writeString(it, tree.toString()) }
            val notified = notifications()
            var shown = 0
            OpenReportAction.open(project, file, workspace, dir) { shown++ }
            assertEquals(key, 0, shown)
            assertEquals(key, 1, notified.size)
        }
    }

    fun `test a valid report opens a tab`() {
        val file = dir.resolve("ok.json").also { Files.writeString(it, ProtocolFixtures.report("2").toString()) }
        var shown: OpenedReport.Opened? = null
        OpenReportAction.open(project, file, workspace, dir) { shown = it }
        assertNotNull(shown)
    }

    fun `test Rerun Failed is disabled for an opened report`() {
        val properties = OpenedReportConsoleProperties(project, DefaultRunExecutor.getRunExecutorInstance(), MutantLocator(OpenReport.paths(dir, workspace)))
        assertNull(properties.createRerunFailedTestsAction(com.intellij.execution.impl.ConsoleViewImpl(project, true).also { disposeOnTearDown(it) }))
    }
}
