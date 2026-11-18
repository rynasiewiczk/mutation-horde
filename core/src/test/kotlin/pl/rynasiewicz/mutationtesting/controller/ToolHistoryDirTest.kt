package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.OsOverride
import java.nio.file.Files
import java.nio.file.Path

class ToolHistoryDirTest {
    private fun fingerprint(value: String, os: String? = "linux") = RunFingerprint(mapOf("run.argv" to value), os)

    @Test
    fun `the directory is stable per adapter and different between adapters`(@TempDir root: Path) {
        val a = ToolHistoryDir.prepare(root, "stryker_net", fingerprint("x"))
        assertEquals(a, ToolHistoryDir.prepare(root, "stryker_net", fingerprint("x")))
        assertNotEquals(a, ToolHistoryDir.prepare(root, "pit_gradle", fingerprint("x")))
        assertTrue(a.startsWith(root.resolve(".mutation")))
        assertTrue(Files.isDirectory(a))
    }

    @Test
    fun `contents survive a run with an unchanged fingerprint`(@TempDir root: Path) {
        val dir = ToolHistoryDir.prepare(root, "s", fingerprint("x"))
        Files.writeString(dir.resolve("baseline.json"), "kept")
        assertEquals("kept", Files.readString(ToolHistoryDir.prepare(root, "s", fingerprint("x")).resolve("baseline.json")))
    }

    @Test
    fun `a changed fingerprint empties the directory before the run`(@TempDir root: Path) {
        val dir = ToolHistoryDir.prepare(root, "s", fingerprint("x"))
        Files.createDirectories(dir.resolve("nested"))
        Files.writeString(dir.resolve("nested/baseline.json"), "old")
        val after = ToolHistoryDir.prepare(root, "s", fingerprint("y"))
        assertEquals(dir, after)
        assertTrue(Files.list(after).use { it.findAny().isEmpty })
    }

    @Test
    fun `a run without a fingerprint starts empty`(@TempDir root: Path) {
        val dir = ToolHistoryDir.prepare(root, "s", fingerprint("x"))
        Files.writeString(dir.resolve("baseline.json"), "old")
        assertFalse(Files.exists(ToolHistoryDir.prepare(root, "s", null).resolve("baseline.json")))
    }

    @Test
    fun `the OS is not part of what is compared`(@TempDir root: Path) {
        val dir = ToolHistoryDir.prepare(root, "s", fingerprint("x", os = "windows"))
        Files.writeString(dir.resolve("baseline.json"), "kept")
        assertTrue(Files.exists(ToolHistoryDir.prepare(root, "s", fingerprint("x", os = "linux")).resolve("baseline.json")))
    }

    @Test
    fun `an adapter that does not mention the placeholder is unaffected`() {
        assertFalse(ToolHistoryDir.used(Adapter(run = listOf("tool", "\${target}"))))
        assertFalse(ToolHistoryDir.used(Adapter(run = listOf("tool", "\$\${historyDir}"))))
        assertTrue(ToolHistoryDir.used(Adapter(run = listOf("tool", "--baseline-dir", "\${historyDir}"))))
        assertTrue(ToolHistoryDir.used(Adapter(run = listOf("tool"), windows = OsOverride(run = listOf("t", "\${historyDir}")))))
    }

    @Test
    fun `two workspaces of one adapter get separate directories, and an unnamed one has its own`(@TempDir root: Path) {
        val a = ToolHistoryDir.prepare(root, "s", fingerprint("x"), "api")
        val b = ToolHistoryDir.prepare(root, "s", fingerprint("x"), "web")
        val unnamed = ToolHistoryDir.prepare(root, "s", fingerprint("x"), null)
        assertEquals(3, setOf(a, b, unnamed).size)
        assertEquals(root.resolve(".mutation/history/s/default/data"), unnamed)
    }

    @Test
    fun `a workspace name cannot escape the history folder`(@TempDir root: Path) {
        val dir = ToolHistoryDir.prepare(root, "s", fingerprint("x"), "../..\\evil")
        assertTrue(dir.normalize().startsWith(root.resolve(".mutation/history/s")), dir.toString())
        assertEquals(root.resolve(".mutation/history/s/default/data"), ToolHistoryDir.prepare(root, "s", fingerprint("x"), ".."))
    }

    @Test
    fun `a failed delete throws and leaves no stamp, so old results never stand under a new fingerprint`(@TempDir root: Path) {
        val dir = ToolHistoryDir.prepare(root, "s", fingerprint("x"))
        Files.writeString(dir.resolve("baseline.json"), "old")
        val failure = runCatching { ToolHistoryDir.prepare(root, "s", fingerprint("y"), delete = { false }) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException, failure.toString())
        assertFalse(Files.exists(dir.parent.resolve(".fingerprint")))
        // With the lock gone, the next run empties the directory even under the old fingerprint.
        assertFalse(Files.exists(ToolHistoryDir.prepare(root, "s", fingerprint("x")).resolve("baseline.json")))
    }
}
