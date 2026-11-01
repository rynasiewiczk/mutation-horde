package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Files
import java.nio.file.Path

class ExplorerNavigationPlatformTest : BasePlatformTestCase() {
    private lateinit var dir: Path

    override fun setUp() {
        super.setUp()
        dir = Files.createTempDirectory("explorer-nav")
        Files.createDirectories(dir.resolve("lib"))
        Files.createDirectories(dir.resolve("test"))
        Files.writeString(dir.resolve("lib/a.dart"), "a\n")
        Files.writeString(dir.resolve("test/a_test.dart"), "t1\nt2\nt3\nt4\n")
    }

    override fun tearDown() {
        try {
            FileEditorManager.getInstance(project).openFiles.forEach(FileEditorManager.getInstance(project)::closeFile)
            dir.toFile().deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    private fun openNames() = FileEditorManager.getInstance(project).openFiles.map { it.name }

    fun `test a target file opens in the editor`() {
        assertTrue(ExplorerNavigation.open(project, dir, "lib/a.dart"))
        assertEquals(listOf("a.dart"), openNames())
    }

    fun `test a related test opens in the editor`() {
        assertTrue(ExplorerNavigation.open(project, dir, "test/a_test.dart"))
        assertEquals(listOf("a_test.dart"), openNames())
    }

    fun `test a folder target opens no editor`() {
        assertTrue(ExplorerNavigation.open(project, dir, "lib"))
        assertTrue(openNames().isEmpty())
    }

    fun `test a missing file reports false`() {
        assertFalse(ExplorerNavigation.open(project, dir, "lib/gone.dart"))
        assertTrue(openNames().isEmpty())
    }

    fun `test a related test opens at the given line`() {
        assertTrue(ExplorerNavigation.open(project, dir, "test/a_test.dart", line = 3))
        val editor = FileEditorManager.getInstance(project).selectedTextEditor!!
        assertEquals(2, editor.caretModel.logicalPosition.line)
    }
}
