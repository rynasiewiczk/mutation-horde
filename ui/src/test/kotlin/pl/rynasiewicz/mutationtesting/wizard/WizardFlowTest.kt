package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import java.nio.file.Files
import java.nio.file.Path

class WizardFlowTest {
    @TempDir
    lateinit var project: Path

    private fun dartPackage(dir: Path = project, name: String = "demo"): Path {
        Files.createDirectories(dir.resolve("lib"))
        Files.writeString(dir.resolve("pubspec.yaml"), "name: $name\n")
        return dir
    }

    private fun flow() = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 8)

    private fun tree(): List<String> = Files.walk(project).use { paths ->
        paths.map { project.relativize(it).toString().replace('\\', '/') }.sorted().toList()
    }

    @Test
    fun `steps go forward and Back keeps the answers`() {
        dartPackage()
        val flow = flow()
        assertEquals(WizardFlow.Step.WORKSPACES, flow.step)
        flow.next()
        assertEquals(WizardFlow.Step.SETTINGS, flow.step)
        val row = flow.rows.single()
        assertEquals("demo", flow.answer(row, "package"))
        flow.setAnswer(row, "package", "renamed")
        flow.jobs = 5
        flow.back()
        assertEquals(WizardFlow.Step.WORKSPACES, flow.step)
        flow.next()

        assertEquals("renamed", flow.answer(row, "package"))
        assertEquals(5, flow.jobs)
    }

    @Test
    fun `jobs prefill is a quarter of the cores`() {
        dartPackage()
        assertEquals(2, flow().jobs)
    }

    @Test
    fun `Next and Finish are disabled until a valid proposal is chosen`() {
        dartPackage(project.resolve("a"))
        dartPackage(project.resolve("a/b"), "b")
        val flow = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = null, cores = 8)
        assertFalse(flow.canFinish())
        assertFalse(flow.canNext(), "nothing checked")
        assertTrue(flow.errors().isNotEmpty())

        flow.rows.forEach { flow.setChecked(it, true) }
        assertFalse(flow.canNext(), "overlapping roots")
        assertTrue(flow.errors().single().contains("overlapping"), flow.errors().toString())

        flow.setChecked(flow.rows.first(), false)
        assertTrue(flow.canNext())
        flow.next()
        assertFalse(flow.canFinish(), "settings step is not the last")
        flow.next()
        assertEquals(WizardFlow.Step.PREVIEW, flow.step)
        assertTrue(flow.canFinish())
    }

    @Test
    fun `an emptied answer keeps the wizard on the settings step`() {
        dartPackage()
        val flow = flow()
        flow.next()
        flow.setAnswer(flow.rows.single(), "package", " ")

        assertFalse(flow.canNext())
        flow.next()
        assertEquals(WizardFlow.Step.SETTINGS, flow.step)
    }

    @Test
    fun `an absolute path in an answer is shown as a step error and the wizard stays on settings`() {
        dartPackage()
        val flow = flow()
        flow.next()
        flow.setAnswer(flow.rows.single(), "package", "--x=C:\\pkg")

        flow.next()

        assertEquals(WizardFlow.Step.SETTINGS, flow.step)
        val error = flow.errors().single()
        assertTrue("adapter.run" in error && "--x=C:\\pkg" in error, error)
        assertFalse(flow.canFinish())
    }

    @Test
    fun `the preview lists every file before anything is written`() {
        dartPackage()
        val before = tree()
        val flow = flow()
        flow.next()
        flow.next()

        val preview = assertInstanceOf(RegenerateDiff.Result.Preview::class.java, flow.preview)
        val paths = preview.changes.map { project.relativize(it.path).toString().replace('\\', '/') }
        assertTrue(ConfigFiles.COMMITTED in paths && ConfigFiles.LOCAL in paths, paths.toString())
        assertTrue(paths.any { it.startsWith(".mutation/adapters/dart_mutant/") }, paths.toString())
        assertEquals(before, tree())
    }

    @Test
    fun `cancelling at any step leaves no files and no gitignore change`() {
        dartPackage()
        Files.writeString(project.resolve(".gitignore"), "build/\n")
        val before = tree()
        val gitignore = Files.readString(project.resolve(".gitignore"))
        val flow = flow()
        flow.next()
        flow.next()
        flow.back()
        flow.next()

        assertEquals(before, tree())
        assertEquals(gitignore, Files.readString(project.resolve(".gitignore")))
    }

    @Test
    fun `finish writes both config files, the gitignore entry and the adapter`() {
        dartPackage()
        val flow = flow()
        flow.next()
        flow.next()

        val done = flow.finish()

        assertEquals(emptyList<ManualMerge>(), done.manualMerges)
        val committed = ConfigJson.read(Files.readString(project.resolve(ConfigFiles.COMMITTED)))
        assertEquals(flow.rows.single().name, committed["workspaces"][0]["name"].asText())
        assertEquals(2, ConfigJson.read(Files.readString(project.resolve(ConfigFiles.LOCAL)))["workspaces"][0]["defaults"]["jobs"].asInt())
        assertTrue(Files.readString(project.resolve(".gitignore")).lines().contains(ConfigFiles.LOCAL))
        assertTrue(Files.isRegularFile(project.resolve(".mutation/adapters/dart_mutant/.adapter-version")))
    }

    @Test
    fun `finish before the preview step is refused`() {
        dartPackage()
        val flow = flow()
        val e = runCatching { flow.finish() }.exceptionOrNull()
        assertInstanceOf(IllegalStateException::class.java, e)
        assertFalse(Files.exists(project.resolve(ConfigFiles.COMMITTED)))
    }

    @Test
    fun `a manually added workspace is proposed when no marker exists`() {
        Files.createDirectories(project.resolve("lib"))
        val flow = flow()
        assertTrue(flow.rows.isEmpty())
        assertEquals(listOf(WorkspaceDetection.Fallback.MANUAL, WorkspaceDetection.Fallback.CUSTOM), flow.fallbacks)
        val dart = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }

        flow.addManual(dart, ".")

        assertTrue(flow.canNext())
    }

    @Test
    fun `a custom workspace writes the skeleton with empty commands and skips extraction`() {
        val flow = flow()
        flow.addCustom("tool", ".")
        flow.next()
        flow.next()

        flow.finish()

        val adapter = ConfigJson.read(Files.readString(project.resolve(ConfigFiles.COMMITTED)))["workspaces"][0]["adapter"]
        assertEquals(0, adapter["describe"].size())
        assertTrue(adapter["mutatesInPlace"].asBoolean())
        assertFalse(Files.exists(project.resolve(".mutation")))
    }
    @Test
    fun `a failed write is reported with what was and was not written, nothing thrown`() {
        dartPackage()
        val local = project.resolve(ConfigFiles.LOCAL)
        val flow = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 8, writeFile = { file, text ->
            if (file == local) throw java.io.IOException("disk full")
            WizardFlow.atomicWrite(file, text)
        })
        flow.next()
        flow.next()

        val done = flow.finish()

        assertTrue(done.failure!!.contains("disk full"), done.failure)
        assertTrue(local in done.notWritten)
        assertFalse(Files.exists(local))
        assertTrue(project.resolve(ConfigFiles.COMMITTED) in done.written)
    }

    @Test
    fun `configs are written after the adapter and the gitignore`() {
        dartPackage()
        val order = mutableListOf<String>()
        val flow = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 8, writeFile = { file, text ->
            order += file.fileName.toString()
            WizardFlow.atomicWrite(file, text)
        })
        flow.next()
        flow.next()

        flow.finish()

        assertEquals(listOf(".gitignore", ConfigFiles.COMMITTED, ConfigFiles.LOCAL), order)
    }

    @Test
    fun `a tree changed after the preview is refused and nothing written`() {
        dartPackage()
        val flow = flow()
        flow.next()
        flow.next()
        val edited = "{\"configVersion\": 1, \"workspaces\": []}"
        Files.writeString(project.resolve(ConfigFiles.COMMITTED), edited)

        val done = flow.finish()

        assertTrue(done.refused)
        assertTrue(done.written.isEmpty())
        assertEquals(edited, Files.readString(project.resolve(ConfigFiles.COMMITTED)))
        assertFalse(Files.exists(project.resolve(ConfigFiles.LOCAL)))
        assertFalse(Files.exists(project.resolve(".mutation")))
        assertTrue(flow.preview is RegenerateDiff.Result.Preview)
    }
}
