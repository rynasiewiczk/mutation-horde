package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import java.nio.file.Files
import java.nio.file.Path

class SurvivorNavigationPlatformTest : BasePlatformTestCase() {
    private lateinit var dir: Path

    override fun setUp() {
        super.setUp()
        dir = Files.createTempDirectory("survivor-nav")
        Files.createDirectories(dir.resolve("lib"))
        Files.writeString(dir.resolve("lib/a.dart"), "int a() => 1 + 2;\nint b() => 3;\n")
    }

    override fun tearDown() {
        try {
            FileEditorManager.getInstance(project).openFiles.forEach(FileEditorManager.getInstance(project)::closeFile)
            dir.toFile().deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    private fun row(file: String = "lib/a.dart", line: Int = 2, column: Int = 5) =
        SurvivorRow(file, file, "1", line, column, "ArithmeticOperator", "b", "x", noCoverage = false, reason = null)

    fun `test double-click puts the caret on the mutant's line and column`() {
        assertTrue(ExplorerNavigation.openMutant(project, dir, null, row()))
        val caret = FileEditorManager.getInstance(project).selectedTextEditor!!.caretModel.logicalPosition
        assertEquals(1, caret.line)
        assertEquals(4, caret.column)
    }

    fun `test a report root rebases the key as the Run window does`() {
        assertTrue(ExplorerNavigation.openMutant(project, dir.parent, dir.fileName.toString(), row()))
    }

    fun `test a line past EOF is reported, never throws`() {
        assertFalse(ExplorerNavigation.openMutant(project, dir, null, row(line = 99)))
    }

    fun `test a deleted file is reported, never throws`() {
        assertFalse(ExplorerNavigation.openMutant(project, dir, null, row(file = "lib/gone.dart")))
    }

    fun `test a key escaping the workspace is reported, never throws`() {
        assertFalse(ExplorerNavigation.openMutant(project, dir, null, row(file = "../outside.dart")))
    }
}
