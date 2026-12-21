package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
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
        flow.next()
        assertEquals(WizardFlow.Step.SETTINGS, flow.step)
        val row = flow.rows.single()
        assertEquals("demo", flow.answer(row, "package"))
        flow.setAnswer(row, "package", "renamed")
        flow.jobs = 5
        flow.back()
        flow.back()
        assertEquals(WizardFlow.Step.WORKSPACES, flow.step)
        flow.next()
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
        flow.next()
        assertEquals(WizardFlow.Step.SETTINGS, flow.step)
        assertTrue(flow.canFinish(), "only new files: the preview is skipped, Finish is offered here")
        assertFalse(flow.canNext())
    }

    @Test
    fun `an emptied answer keeps the wizard on the settings step`() {
        dartPackage()
        val flow = flow()
        flow.next()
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
        flow.next()
        flow.setAnswer(flow.rows.single(), "package", "--x=C:\\pkg")

        flow.next()

        assertEquals(WizardFlow.Step.SETTINGS, flow.step)
        val error = flow.errors().single()
        assertTrue("adapter.listTargets" in error && "--x=C:\\pkg" in error, error)
        assertFalse(flow.canFinish())
    }

    @Test
    fun `the preview lists every file before anything is written`() {
        dartPackage()
        val before = tree()
        val flow = flow()
        flow.next()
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
        flow.next()

        flow.finish()

        val adapter = ConfigJson.read(Files.readString(project.resolve(ConfigFiles.COMMITTED)))["workspaces"][0]["adapter"]
        assertEquals(0, adapter["describe"].size())
        assertTrue(adapter["mutatesInPlace"].asBoolean())
        assertFalse(Files.exists(project.resolve(".mutation")))
    }

    @Test
    fun `overlapping custom workspaces are checked with no descriptors bundled`() {
        val flow = WizardFlow(project, emptyList(), mainRoot = project, cores = 8)
        flow.addCustom("outer", ".")
        flow.addCustom("inner", "sub")

        assertEquals(listOf("Workspaces outer (.) and inner (sub) have overlapping roots"), flow.errors())
    }

    @Test
    fun `a Dart workspace nested in a C# workspace can go on and is noted`() {
        val bundled = AdapterDescriptors.bundled()
        val flow = WizardFlow(project, bundled, mainRoot = project, cores = 8)
        flow.addManual(bundled.single { it.id == "stryker-net" }, ".")
        flow.addManual(bundled.single { it.id == "dart_mutant" }, "Clients/FlutterApp")

        assertEquals(emptyList<String>(), flow.errors())
        assertTrue(flow.canNext())
        assertEquals(1, flow.notes().size, flow.notes().toString())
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
        val adapter = project.resolve(".mutation/adapters/dart_mutant/.adapter-version")
        var adapterBeforeConfig = false
        val flow = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 8, writeFile = { file, text ->
            order += file.fileName.toString()
            if (file.fileName.toString() == ConfigFiles.COMMITTED) adapterBeforeConfig = Files.isRegularFile(adapter)
            WizardFlow.atomicWrite(file, text)
        })
        flow.next()
        flow.next()
        flow.next()

        flow.finish()

        assertEquals(listOf(".gitignore", ConfigFiles.COMMITTED, ConfigFiles.LOCAL), order)
        assertTrue(adapterBeforeConfig, "the adapter is extracted before the committed config is written")
    }

    @Test
    fun `a tree changed after the preview is refused and nothing written`() {
        dartPackage()
        val flow = flow()
        flow.next()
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
    private fun mavenProject(dir: Path = project): Path {
        Files.createDirectories(dir)
        Files.writeString(dir.resolve("pom.xml"), "<project><artifactId>demo</artifactId></project>\n")
        return dir
    }

    private fun toPreview(flow: WizardFlow): WizardFlow {
        flow.next()
        flow.next()
        flow.next()
        flow.next()
        return flow
    }

    private fun shown(flow: WizardFlow) = assertInstanceOf(RegenerateDiff.Result.Preview::class.java, flow.preview)

    private fun workspaceIn(file: String) = ConfigJson.read(Files.readString(project.resolve(file)))["workspaces"][0]

    @Test
    fun `timeout is asked only for an adapter that enforces one`() {
        dartPackage(project.resolve("dart"))
        mavenProject(project.resolve("java"))
        val flow = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = null, cores = 8)
        flow.rows.forEach { flow.setChecked(it, true) }

        val dart = flow.rows.single { it.descriptor?.id == "dart_mutant" }
        val pit = flow.rows.single { it.descriptor?.id == "pit-maven" }

        assertInstanceOf(Integer::class.java, flow.timeout(dart))
        assertEquals(null, flow.timeout(pit))
    }

    @Test
    fun `jobs is asked only when a checked adapter declares parallelJobs`() {
        dartPackage(project.resolve("dart"))
        mavenProject(project.resolve("java"))
        val flow = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = null, cores = 8)
        flow.rows.forEach { flow.setChecked(it, true) }
        assertTrue(flow.asksJobs())
        flow.setChecked(flow.rows.single { it.descriptor?.id == "dart_mutant" }, false)
        assertFalse(flow.asksJobs())
        flow.jobs = 0
        flow.next()
        flow.next()
        assertTrue(flow.errors().none { "Jobs" in it }, flow.errors().toString())
    }

    @Test
    fun `a set timeout lands in defaults timeout and below 1 blocks Next`() {
        dartPackage()
        val flow = flow()
        flow.next()
        flow.next()
        val row = flow.rows.single()

        flow.setTimeout(row, 0)
        assertFalse(flow.canNext())
        assertTrue(flow.errors().any { "timeout" in it }, flow.errors().toString())

        flow.setTimeout(row, 123)
        flow.next()
        flow.finish()

        val timeouts = listOf(ConfigFiles.COMMITTED, ConfigFiles.LOCAL).mapNotNull { workspaceIn(it)["defaults"]?.get("timeout")?.asInt() }
        assertEquals(listOf(123), timeouts)
    }

    @Test
    fun `a newer configVersion on disk is a preview error and Finish stays disabled`() {
        dartPackage()
        Files.writeString(project.resolve(ConfigFiles.COMMITTED), """{"configVersion": 99}""")

        val flow = toPreview(flow())

        assertEquals(WizardFlow.Step.PREVIEW, flow.step)
        assertTrue(flow.errors().single().contains("99"), flow.errors().toString())
        assertFalse(flow.canFinish())
    }

    @Test
    fun `a re-run keeps the name of the configured workspace at the same root`() {
        dartPackage()
        Files.writeString(project.resolve(ConfigFiles.COMMITTED), """{"configVersion": 1, "workspaces": [{"name": "old", "root": "."}]}""")

        val flow = toPreview(flow())

        assertEquals(listOf("old"), flow.rows.map { it.name })
        assertTrue(shown(flow).warnings.isEmpty(), shown(flow).warnings.toString())
    }

    @Test
    fun `a re-run keeps a configured workspace that was not detected`() {
        dartPackage(project.resolve("app"))
        Files.writeString(
            project.resolve(ConfigFiles.COMMITTED),
            """{"configVersion": 1, "workspaces": [{"name": "kept", "root": "vanished", "adapter": {"marker": "mine"}}]}""",
        )

        val flow = toPreview(flow())
        assertEquals(emptyList<String>(), flow.errors(), "step ${flow.step}")
        val done = flow.finish()

        assertTrue(flow.rows.any { it.name == "kept" && it.checked }, flow.rows.map { it.name }.toString())
        assertTrue(shown(flow).warnings.isEmpty(), shown(flow).warnings.toString())
        val written = ConfigJson.read(Files.readString(project.resolve(ConfigFiles.COMMITTED)))["workspaces"]
        val kept = written.single { it["name"].asText() == "kept" }
        assertEquals("mine", kept["adapter"]["marker"].asText())
        assertFalse(done.custom, "a preserved workspace is not a custom adapter")
    }

    @Test
    fun `unchecking a configured workspace is the way to remove it and warns`() {
        dartPackage()
        Files.writeString(
            project.resolve(ConfigFiles.COMMITTED),
            """{"configVersion": 1, "workspaces": [{"name": "gone", "root": "vanished"}]}""",
        )
        val flow = flow()
        flow.setChecked(flow.rows.single { it.name == "gone" }, false)

        toPreview(flow)

        assertTrue(shown(flow).warnings.any { "'gone'" in it && "removed" in it }, shown(flow).warnings.toString())
    }

    @Test
    fun `a modified extracted adapter is a manual merge and left untouched`() {
        dartPackage()
        toPreview(flow()).finish()
        val edited = project.resolve(".mutation/adapters/dart_mutant/pubspec.yaml")
        Files.writeString(edited, "name: mine\n")

        val flow = toPreview(flow())
        val done = flow.finish()

        assertTrue(shown(flow).manualMerges.isNotEmpty())
        assertEquals(listOf("dart_mutant"), done.manualMerges.map { it.adapter })
        assertEquals("name: mine\n", Files.readString(edited))
    }

    @Test
    fun `Back from the preview and a changed answer gives a new preview`() {
        dartPackage()
        val flow = toPreview(flow())
        val row = flow.rows.single()

        flow.back()
        flow.setAnswer(row, "package", "renamed_pkg")
        flow.next()

        val committed = shown(flow).changes.single { it.path == project.resolve(ConfigFiles.COMMITTED) }
        assertTrue("renamed_pkg" in committed.after.orEmpty(), committed.after)
    }

    @Test
    fun `two workspaces with one name are an error`() {
        dartPackage()
        val flow = flow()
        Files.createDirectories(project.resolve("other/lib"))
        flow.addCustom(flow.rows.single().name, "other")

        assertFalse(flow.canNext())
        assertTrue(flow.errors().any { "named" in it }, flow.errors().toString())
    }
    private val missing = VersionProbe { _, _, _ -> VersionProbe.Output.NotStarted }

    @Test
    fun `a missing tool is a preview note in plain words with its hint, and Finish stays enabled`() {
        dartPackage()
        val flow = toPreview(WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 8, probe = missing))

        val notes = flow.prerequisiteNotes()

        val flutter = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }.prerequisites.first { it.id == "flutter" }
        assertTrue(notes.any { flutter.description in it && "Not found" in it && flutter.hint in it }, notes.toString())
        assertTrue(notes.none { "MISSING" in it || "TOO_OLD" in it }, notes.toString())
        assertTrue(flow.canFinish())
    }

    @Test
    fun `reaching Preview starts no process`() {
        dartPackage()
        var calls = 0
        val counting = VersionProbe { _, _, _ -> calls++; VersionProbe.Output.NotStarted }
        val flow = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 8, probe = counting)
        flow.next()
        flow.next()
        val before = calls

        flow.prerequisiteNotes()

        assertEquals(WizardFlow.Step.SETTINGS, flow.step)
        assertTrue(flow.canFinish())
        assertEquals(before, calls)
    }

    @Test
    fun `a row still being checked reads Checking and the note shows only then`() {
        dartPackage()
        lateinit var flow: WizardFlow
        val seen = mutableListOf<List<String>>()
        var armed = false
        val spying = VersionProbe { _, _, _ ->
            if (armed) seen += flow.prerequisiteNotes()
            VersionProbe.Output.NotStarted
        }
        flow = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 8, probe = spying)
        flow.next()
        armed = true

        flow.prerequisites!!.recheck()

        assertTrue(seen.isNotEmpty())
        val during = seen.first()
        assertTrue(during.any { it.endsWith(": Checking…") }, during.toString())
        assertTrue(PrerequisiteReport.STILL_CHECKING_NOTE in during, during.toString())
        val after = flow.prerequisiteNotes()
        assertTrue(after.none { "Checking…" in it } && PrerequisiteReport.STILL_CHECKING_NOTE !in after, after.toString())
    }

    @Test
    fun `a guide task finishing after Preview opened updates the notes, Finish enabled throughout`() {
        dartPackage()
        var found = false
        val probe = VersionProbe { _, _, _ ->
            if (found) VersionProbe.Output.Exited(0, "Flutter 99.0.0 channel stable", "") else VersionProbe.Output.NotStarted
        }
        val flow = toPreview(WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 8, probe = probe))
        assertTrue(flow.prerequisiteNotes().any { "Not found" in it })
        assertTrue(flow.canFinish())

        found = true
        flow.prerequisites!!.recheck()

        assertTrue(flow.prerequisiteNotes().none { "Not found" in it }, flow.prerequisiteNotes().toString())
        assertTrue(flow.canFinish())
    }

    @Test
    fun `a recheck whose probe throws leaves no row stuck on Checking`() {
        dartPackage()
        var explode = false
        val probe = VersionProbe { _, _, _ -> if (explode) throw IllegalStateException("probe exploded") else VersionProbe.Output.NotStarted }
        val flow = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 8, probe = probe)
        flow.next()
        val before = flow.prerequisites!!.rows
        explode = true

        assertThrows<IllegalStateException> { flow.prerequisites!!.recheck() }

        assertEquals(before, flow.prerequisites!!.rows)
        assertTrue(flow.prerequisiteNotes().none { "Checking…" in it }, flow.prerequisiteNotes().toString())
    }

    @Test
    fun `a throwing probe becomes one note line, nothing thrown`() {
        dartPackage()
        val boom = VersionProbe { _, _, _ -> throw IllegalStateException("probe exploded") }
        val flow = toPreview(WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 8, probe = boom))

        assertTrue("probe exploded" in flow.prerequisiteNote.orEmpty(), flow.prerequisiteNote)
        val notes = flow.prerequisiteNotes()

        assertEquals(1, notes.size, notes.toString())
        assertTrue("probe exploded" in notes.single(), notes.toString())
    }

    @Test
    fun `a failed extraction lists every planned adapter and file not written`() {
        dartPackage(project.resolve("a"))
        mavenProject(project.resolve("b"))
        var calls = 0
        val flow = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = null, cores = 8, extractAdapter = { target ->
            if (calls++ == 0) throw java.io.IOException("extraction failed")
            AdapterExtraction.extract(target.workspaceRoot, target.descriptor, target.contents)
        })
        flow.rows.forEach { flow.setChecked(it, true) }
        toPreview(flow)

        val done = flow.finish()

        assertTrue(done.failure!!.contains("extraction failed"), done.failure)
        val expected = flow.rows.map { project.resolve(it.root).resolve(".mutation/adapters/${it.descriptor!!.adapter}") } +
            listOf(project.resolve(".gitignore"), project.resolve(ConfigFiles.COMMITTED), project.resolve(ConfigFiles.LOCAL))
        assertEquals(expected.toSet(), done.notWritten.toSet())
        assertTrue(done.written.isEmpty())
        assertFalse(Files.exists(project.resolve(ConfigFiles.COMMITTED)))
    }

    @Test
    fun `the prerequisites step sits between workspaces and settings, both ways`() {
        dartPackage()
        val flow = flow()
        val forward = mutableListOf(flow.step)
        repeat(2) { flow.next(); forward += flow.step }
        val backward = mutableListOf(flow.step)
        repeat(2) { flow.back(); backward += flow.step }

        val order = listOf(WizardFlow.Step.WORKSPACES, WizardFlow.Step.PREREQUISITES, WizardFlow.Step.SETTINGS)
        assertEquals(order, forward)
        assertEquals(order.reversed(), backward)
    }

    @Test
    fun `a project with only new files skips the preview and finishes from the last step`() {
        dartPackage()
        val flow = flow()
        flow.next()
        flow.next()

        assertEquals(WizardFlow.Step.SETTINGS, flow.step)
        assertTrue(flow.displayedChanges.isEmpty())
        assertTrue(flow.canFinish())
        assertFalse(flow.canNext())
        flow.finish()
        assertTrue(Files.exists(project.resolve(ConfigFiles.COMMITTED)))
    }

    @Test
    fun `the preview lists only files whose lines really change`() {
        dartPackage()
        Files.writeString(project.resolve(ConfigFiles.COMMITTED), """{"configVersion": 1, "workspaces": []}""")
        val flow = flow()
        flow.next()
        flow.next()
        assertEquals(WizardFlow.Step.SETTINGS, flow.step)
        assertTrue(flow.canNext())
        flow.next()

        assertEquals(WizardFlow.Step.PREVIEW, flow.step)
        val shown = flow.displayedChanges
        assertTrue(shown.isNotEmpty())
        assertTrue(shown.all { it.before != null && (it.after == null || it.before!!.lines() != it.after!!.lines()) }, shown.toString())
    }

    @Test
    fun `Next stays enabled on the prerequisites step with MISSING rows`() {
        dartPackage()
        val flow = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 8, probe = missing)
        flow.next()

        val guide = flow.prerequisites!!
        assertTrue(guide.rows.any { it.status == PrerequisiteCheck.Status.MISSING }, guide.rows.toString())
        assertTrue(guide.warning != null)
        assertTrue(flow.errors().isEmpty(), flow.errors().toString())
        assertTrue(flow.canNext())
        flow.next()
        assertEquals(WizardFlow.Step.SETTINGS, flow.step)
    }

    @Test
    fun `a custom-only selection shows an empty prerequisites step with a note and goes on`() {
        val flow = flow()
        flow.addCustom("tool", ".")
        flow.next()

        assertEquals(WizardFlow.Step.PREREQUISITES, flow.step)
        assertTrue(flow.prerequisites!!.rows.isEmpty())
        assertEquals(WizardFlow.NO_BUNDLED_DESCRIPTOR, flow.prerequisiteNote)
        assertFalse(flow.canNext(), "no settings and nothing to preview: this is the last step")
        assertTrue(flow.canFinish())
    }

    @Test
    fun `pre-detected rows are used without scanning the project`() {
        dartPackage()
        val detected = WorkspaceDetection.Detected(emptyList(), emptyList())
        val flow = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 8, detected = detected)
        assertTrue(flow.rows.isEmpty())
        assertEquals(detected.fallbacks, flow.fallbacks)
    }

    @Test
    fun `the scan polls cancellation once per directory`() {
        Files.createDirectories(project.resolve("a/b"))
        Files.createDirectories(project.resolve("c"))
        var polls = 0
        WorkspaceDetection.detect(project, AdapterDescriptors.bundled(), project) { polls++ }
        assertEquals(4, polls)
    }

    @Test
    fun `a cancelled scan stops the walk and opens nothing`() {
        Files.createDirectories(project.resolve("a"))
        val events = mutableListOf<String>()
        val scan = WizardFlow.scan { WorkspaceDetection.detect(project, AdapterDescriptors.bundled(), project) { throw java.util.concurrent.CancellationException() } }
        assertEquals(WizardFlow.Scan.Cancelled, scan)
        WizardFlow.launch(scan, open = { events += "open" }, error = { _, _ -> events += "error" })
        assertTrue(events.isEmpty())
    }

    @Test
    fun `a detection exception shows an error with details and no wizard`() {
        val events = mutableListOf<String>()
        val scan = WizardFlow.scan { throw java.io.UncheckedIOException(java.io.IOException("disk gone")) }
        WizardFlow.launch(scan, open = { events += "open" }, error = { headline, details ->
            events += "error"
            assertFalse(headline.contains("Exception"))
            assertTrue(details.contains("disk gone"))
            assertTrue(details.contains("UncheckedIOException"))
        })
        assertEquals(listOf("error"), events)
    }

    @Test
    fun `the wizard opens only after the scan has finished`() {
        dartPackage()
        val events = mutableListOf<String>()
        val scan = WizardFlow.scan {
            events += "scan"
            WorkspaceDetection.detect(project, AdapterDescriptors.bundled(), project)
        }
        WizardFlow.launch(scan, open = { events += "open:${it.proposals.size}" }, error = { _, _ -> events += "error" })
        assertEquals(listOf("scan", "open:1"), events)
    }
}
