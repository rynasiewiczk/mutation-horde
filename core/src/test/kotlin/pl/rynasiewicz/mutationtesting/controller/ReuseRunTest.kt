package pl.rynasiewicz.mutationtesting.controller

import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.Concurrency
import pl.rynasiewicz.mutationtesting.config.EventChannel
import pl.rynasiewicz.mutationtesting.config.SourceFiles
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.RecordResult
import pl.rynasiewicz.mutationtesting.history.ReusedFile
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.writeText

/** A run that reuses the previous run's statuses for unchanged files, against a fake adapter and a real history store. */
class ReuseRunTest {
    @TempDir
    lateinit var root: Path

    private val prefix = "@@ "
    private val launched = mutableListOf<List<String>>()
    private val reports = mutableListOf<String>()
    private val fingerprint = mapOf(Fingerprint.RUN_ARGV to "run")
    private val testPath = "test/a_test.dart"

    private inner class FakeLauncher : ProcessLauncher {
        override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess {
            launched += argv
            if (argv.first() == "run") {
                root.resolve("out").also(Files::createDirectories).resolve("report.json").writeText(reports.removeFirst())
            }
            val stdout = if (argv.first() == "run") "$prefix{\"type\":\"runFinished\",\"report\":\"out/report.json\"}\n" else ""
            return object : AdapterProcess {
                override val stdout: InputStream = ByteArrayInputStream(stdout.toByteArray())
                override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
                override val tree: ProcNode = FakeNode(argv.first())
                override fun waitFor(timeout: Duration) = true
                override fun exitCode() = 0
            }
        }
    }

    private object NoLock : EditorLock {
        override fun lock(files: List<Path>) = Unit
        override fun unlock(files: List<Path>) = Unit
    }

    private fun workspace(vararg extra: Capability) = Workspace(
        name = "app",
        adapter = Adapter(
            prepare = listOf("prepare"), run = listOf("run", "\${target}"), cleanup = listOf("cleanup"), events = EventChannel.STDOUT, eventPrefix = prefix,
            capabilities = listOf(Capability.FILE_TARGET) + extra,
        ),
        concurrency = Concurrency(parallelRuns = 1),
    )

    private val history by lazy { HistoryStore(root.resolve("history"), "app", Storage(reportName = "{runId}.json")) }
    private var clock = 1_000L
    private fun controller() = MutationRunController(CommandRunner(FakeLauncher(), RunSlots(), NoLock)) { clock++ }

    private fun mutant(id: String, line: Int, status: String, killedBy: String? = null) =
        """{"id":"$id","mutatorName":"Arithmetic","replacement":"x","status":"$status",
            "location":{"start":{"line":$line,"column":1},"end":{"line":$line,"column":4}}
            ${killedBy?.let { ""","killedBy":["$it"]""" }.orEmpty()}}"""

    private fun file(language: String, source: String, vararg mutants: String) =
        """{"language":"$language","source":${ConfigJson.mapper.writeValueAsString(source)},"mutants":[${mutants.joinToString(",")}]}"""

    private fun report(files: Map<String, String>, testName: String) =
        """{"schemaVersion":"2","thresholds":{"high":80,"low":60},
            "files":{${files.entries.joinToString(",") { "\"${it.key}\":${it.value}" }}},
            "testFiles":{"$testPath":{"tests":[{"id":"0","name":"$testName"}]}}}"""

    private fun write(path: String, text: String) {
        root.resolve(path).also { Files.createDirectories(it.parent) }.writeText(text)
    }

    private val sourceA = "int a() => 1 + 2;\nint a2() => 3 + 4;\n"
    private val sourceB = "int b() => 1 + 2;\nint b2() => 3 + 4;\n"
    private val allFiles = listOf("lib/a.dart", "lib/b.dart")

    private fun inputs(vararg paths: String) = ReuseRequest(
        current = CurrentInputs(fingerprint = fingerprint, hashFiles = { Watch.hashFiles(root, it) }),
        files = paths.associateWith { FileInputs(setOf(testPath), Closure(setOf(it), Closures.digest(Watch.hashFiles(root, setOf(it)), setOf(testPath)))) },
    )

    private fun run(workspace: Workspace, target: String, observer: RecordingObserver = RecordingObserver(), vararg paths: String = allFiles.toTypedArray()): ControllerRun {
        val targetFiles = target.split(",").map { root.resolve(it) }
        val context = RunContext(root, mapOf("target" to target), { null }, targetFiles = targetFiles)
        return controller().run(
            RunSpec(
                workspace, target, context, RunMode.Full(reuse = inputs(*paths)),
                fingerprint = RunFingerprint(fingerprint), usedTests = mapOf(testPath to listOf("import")),
            ),
            observer, history,
        )
    }

    private fun firstRun() {
        write("lib/a.dart", sourceA)
        write("lib/b.dart", sourceB)
        write(testPath, "test")
        reports += report(
            mapOf(
                "lib/a.dart" to file("dart", sourceA, mutant("0", 1, "Killed", "0"), mutant("1", 2, "Survived")),
                "lib/b.dart" to file("dart", sourceB, mutant("2", 1, "Killed", "0"), mutant("3", 2, "Survived")),
            ),
            "first",
        )
        run(workspace(), allFiles.joinToString(","))
    }

    /** For each file: its mutants' status, line and the test files that killed it, ignoring ids and test names. */
    private fun shape(report: JsonNode): Map<String, List<String>> {
        val owners = report["testFiles"].properties().flatMap { (key, f) -> f["tests"].map { it["id"].asText() to key } }.toMap()
        return report["files"].properties().associate { (key, f) ->
            key to f["mutants"].map { m ->
                "${m["location"]["start"]["line"].asInt()} ${m["status"].asText()} " + m["killedBy"]?.map { owners.getValue(it.asText()) }.orEmpty()
            }.sorted()
        }
    }

    private fun stored(entry: HistoryEntry) = ConfigJson.read(Files.readString(root.resolve("history").resolve(entry.report)))

    @Test
    fun `a changed file is re-tested alone and the merged report equals a full run's`() {
        firstRun()
        write("lib/b.dart", sourceB + "// edited\n")
        launched.clear()
        // The adapter's second report numbers its mutants from "0" again, as does the stored one.
        reports += report(mapOf("lib/b.dart" to file("dart", sourceB + "// edited\n", mutant("0", 1, "Survived"), mutant("1", 2, "Killed", "0"))), "second")
        val result = run(workspace(), allFiles.joinToString(","))
        assertEquals(listOf("lib/b.dart"), launched.single { it.first() == "run" }.drop(1))
        val entry = (result.record as RecordResult.Stored).entry
        assertFalse(entry.partial)
        assertEquals(ReuseSummary(reused = 1, total = 2), result.reuse)

        // A full run over the same inputs gives the same per-file results.
        val fullHistory = HistoryStore(root.resolve("fullhistory"), "app", Storage(reportName = "{runId}.json"))
        reports += report(
            mapOf(
                "lib/a.dart" to file("dart", sourceA, mutant("0", 1, "Killed", "0"), mutant("1", 2, "Survived")),
                "lib/b.dart" to file("dart", sourceB + "// edited\n", mutant("2", 1, "Survived"), mutant("3", 2, "Killed", "0")),
            ),
            "second",
        )
        val context = RunContext(root, mapOf("target" to "lib"), { null })
        val fullEntry = (controller().run(RunSpec(workspace(), "lib", context), RecordingObserver(), fullHistory).record as RecordResult.Stored).entry
        assertEquals(fullEntry.statuses, entry.statuses)
        val merged = stored(entry)
        val fullReport = ConfigJson.read(Files.readString(root.resolve("fullhistory").resolve(fullEntry.report)))
        assertEquals(shape(fullReport), shape(merged))
    }

    @Test
    fun `a narrowed run still gets the history directory`() {
        firstRun()
        write("lib/b.dart", sourceB + "// edited\n")
        launched.clear()
        reports += report(mapOf("lib/b.dart" to file("dart", sourceB + "// edited\n", mutant("0", 1, "Survived"), mutant("1", 2, "Killed", "0"))), "second")
        val base = workspace()
        val withHistory = base.copy(adapter = base.adapter!!.copy(run = listOf("run", "\${target}", "\${historyDir}")))
        run(withHistory, allFiles.joinToString(","))
        val argv = launched.single { it.first() == "run" }
        assertEquals("lib/b.dart", argv[1])
        assertEquals(root.resolve(".mutation/history/adapter/app/data").toAbsolutePath(), Path.of(argv[2]).toAbsolutePath())
    }

    @Test
    fun `reused mutants keep their mutant keys`() {
        firstRun()
        val first = history.load().entries.single()
        write("lib/b.dart", sourceB + "// edited\n")
        reports += report(mapOf("lib/b.dart" to file("dart", sourceB + "// edited\n", mutant("0", 1, "Survived"), mutant("1", 2, "Killed", "0"))), "second")
        val entry = (run(workspace(), allFiles.joinToString(",")).record as RecordResult.Stored).entry
        val keyed = first.statuses.filterKeys { "lib/a.dart" in it }
        assertEquals(2, keyed.size)
        assertEquals(keyed, entry.statuses.filterKeys { "lib/a.dart" in it })
    }

    @Test
    fun `merging remaps mutant and test ids when both reports use the same ones`() {
        firstRun()
        write("lib/b.dart", sourceB + "// edited\n")
        reports += report(mapOf("lib/b.dart" to file("dart", sourceB + "// edited\n", mutant("0", 1, "Survived"), mutant("1", 2, "Killed", "0"))), "second")
        val merged = stored((run(workspace(), allFiles.joinToString(",")).record as RecordResult.Stored).entry)
        val ids = merged["files"].properties().flatMap { (_, f) -> f["mutants"].map { it["id"].asText() } }
        assertEquals(4, ids.toSet().size, ids.toString())
        // The reused mutant killed by the first run's test "0" still names that test, not the second run's "0".
        val names = merged["testFiles"][testPath]["tests"].associate { it["id"].asText() to it["name"].asText() }
        assertEquals(setOf("first", "second"), names.values.toSet())
        val reusedKiller = merged["files"]["lib/a.dart"]["mutants"].first { it["status"].asText() == "Killed" }["killedBy"].single().asText()
        assertEquals("first", names.getValue(reusedKiller))
        val freshKiller = merged["files"]["lib/b.dart"]["mutants"].first { it["status"].asText() == "Killed" }["killedBy"].single().asText()
        assertEquals("second", names.getValue(freshKiller))
    }

    @Test
    fun `everything reused launches no adapter and stores a full run that clears staleness`() {
        firstRun()
        launched.clear()
        val observer = RecordingObserver()
        val result = run(workspace(), allFiles.joinToString(","), observer)
        assertEquals(emptyList<List<String>>(), launched)
        val entry = (result.record as RecordResult.Stored).entry
        assertFalse(entry.partial)
        assertFalse(entry.audit)
        assertEquals(2, history.load().entries.size)
        assertTrue(RunOutcome.Finished::class.isInstance(result.run.outcome))
        assertEquals(ReuseSummary(reused = 2, total = 2), result.reuse)
        assertTrue("Reused 2 of 2 files" in observer.output.joinToString("\n"), observer.output.toString())
        val now = CurrentInputs(fingerprint = fingerprint, manifests = emptyMap(), watched = emptyMap(), allTests = listOf(testPath), hashFiles = { Watch.hashFiles(root, it) })
        assertEquals(StaleReason.FRESH, staleness(history.lastFullFor(allFiles.joinToString(",")), now, running = false).reason)
        assertEquals(4, result.reconciled!!.mutants.size)
    }

    @Test
    fun `an adapter without fileTarget runs everything with one info line`() {
        firstRun()
        launched.clear()
        reports += report(
            mapOf("lib/a.dart" to file("dart", sourceA, mutant("0", 1, "Killed", "0")), "lib/b.dart" to file("dart", sourceB, mutant("1", 1, "Killed", "0"))),
            "second",
        )
        val observer = RecordingObserver()
        val noFileTarget = workspace().let { it.copy(adapter = it.adapter!!.copy(capabilities = emptyList())) }
        val result = run(noFileTarget, allFiles.joinToString(","), observer)
        assertEquals(allFiles.joinToString(","), launched.single { it.first() == "run" }[1])
        assertEquals(1, observer.output.count { ReuseWiring.NO_FILE_TARGET_NOTE == it })
        assertEquals(null, result.reuse)
    }

    private fun sourced(include: List<String>? = listOf("lib/**/*.dart")) = workspace().let { it.copy(sources = include?.let(::SourceFiles)) }

    private val withArb = allFiles + "lib/app_en.arb"

    /** A first full run over [withArb] whose report gives the arb file [arbMutants]. */
    private fun firstRunWithArb(workspace: Workspace, vararg arbMutants: String) {
        write("lib/a.dart", sourceA)
        write("lib/b.dart", sourceB)
        write("lib/app_en.arb", "{}")
        write(testPath, "test")
        reports += report(
            mapOf(
                "lib/a.dart" to file("dart", sourceA, mutant("0", 1, "Killed", "0")),
                "lib/b.dart" to file("dart", sourceB, mutant("1", 1, "Killed", "0")),
                "lib/app_en.arb" to file("arb", "{}", *arbMutants),
            ),
            "first",
        )
        run(workspace, withArb.joinToString(","), RecordingObserver(), *withArb.toTypedArray())
        launched.clear()
    }

    @Test
    fun `a non-source file without prior mutants is left out of the plan so everything can be reused`() {
        firstRunWithArb(sourced())
        val observer = RecordingObserver()
        val result = run(sourced(), withArb.joinToString(","), observer, *withArb.toTypedArray())
        assertEquals(emptyList<List<String>>(), launched)
        assertEquals(ReuseSummary(reused = 2, total = 2), result.reuse)
        assertTrue("Reused 2 of 2 files" in observer.output.joinToString("\n"), observer.output.toString())
    }

    @Test
    fun `a non-source file that has prior mutants stays in the plan`() {
        firstRunWithArb(sourced(), mutant("2", 1, "Killed", "0"))
        val result = run(sourced(), withArb.joinToString(","), RecordingObserver(), *withArb.toTypedArray())
        assertEquals(ReuseSummary(reused = 3, total = 3), result.reuse)
    }

    @Test
    fun `without sources include every target file stays in the plan`() {
        firstRunWithArb(sourced(include = null))
        reports += report(mapOf("lib/app_en.arb" to file("arb", "{}")), "second")
        val result = run(sourced(include = null), withArb.joinToString(","), RecordingObserver(), *withArb.toTypedArray())
        assertEquals(2 to 3, result.reuse!!.reused to result.reuse!!.total)
        assertEquals("lib/app_en.arb", launched.single { it.first() == "run" }[1])
    }

    @Test
    fun `a source file with no mutants is named in the summary as always tested again`() {
        write("lib/a.dart", sourceA)
        write("lib/empty.dart", "int e() => 1;\n")
        write(testPath, "test")
        val files = listOf("lib/a.dart", "lib/empty.dart")
        reports += report(mapOf("lib/a.dart" to file("dart", sourceA, mutant("0", 1, "Killed", "0")), "lib/empty.dart" to file("dart", "int e() => 1;\n")), "first")
        run(sourced(), files.joinToString(","), RecordingObserver(), *files.toTypedArray())
        launched.clear()
        reports += report(mapOf("lib/empty.dart" to file("dart", "int e() => 1;\n")), "second")
        val observer = RecordingObserver()
        val result = run(sourced(), files.joinToString(","), observer, *files.toTypedArray())
        assertEquals(1, result.reuse!!.reused)
        val text = observer.output.joinToString("\n")
        assertTrue("lib/empty.dart" in text && "no mutants" in text, text)
    }

    private fun editedB(vararg mutants: String, extra: Map<String, String> = emptyMap()) =
        report(mapOf("lib/b.dart" to file("dart", sourceB + "// edited\n", *mutants)) + extra, "second")

    @Test
    fun `a reused file records where it was first verified and keeps that time across runs`() {
        firstRun()
        val first = history.load().entries.single()
        write("lib/b.dart", sourceB + "// edited\n")
        reports += editedB(mutant("0", 1, "Survived"), mutant("1", 2, "Killed", "0"))
        val second = (run(workspace(), allFiles.joinToString(",")).record as RecordResult.Stored).entry
        assertEquals(mapOf("lib/a.dart" to ReusedFile(first.runId, 1, first.startedAtMillis!!)), second.reused)
        val third = (run(workspace(), allFiles.joinToString(",")).record as RecordResult.Stored).entry
        assertEquals(ReusedFile(first.runId, 2, first.startedAtMillis!!), third.reused!!.getValue("lib/a.dart"))
        assertEquals(ReusedFile(second.runId, 1, second.startedAtMillis!!), third.reused!!.getValue("lib/b.dart"))
        assertEquals(first.startedAtMillis, third.verifiedSinceMillis)
    }

    @Test
    fun `the first run of a chain reused nothing and stores no reused files`() {
        firstRun()
        assertEquals(null, history.load().entries.single().reused)
    }

    @Test
    fun `an entry stored before reuse was recorded reads as having reused nothing`() {
        firstRun()
        val file = Files.list(root.resolve("history")).use { it.toList() }.single { it.fileName.toString().endsWith(HistoryStore.ENTRY_SUFFIX) }
        val stripped = ConfigJson.read(Files.readString(file)).deepCopy<com.fasterxml.jackson.databind.node.ObjectNode>().also { it.remove("reused") }
        file.writeText(ConfigJson.mapper.writeValueAsString(stripped))
        val entry = history.load().entries.single()
        assertEquals(null, entry.reused)
        assertEquals(entry.startedAtMillis, entry.verifiedSinceMillis)
    }

    @Test
    fun `an everything-reused run reports a report path that resolves against the workspace root`() {
        firstRun()
        val outcome = run(workspace(), allFiles.joinToString(",")).run.outcome as RunOutcome.Finished
        assertTrue(Files.exists(root.resolve(outcome.report)), outcome.report)
    }

    @Test
    fun `an unreadable stored report disables reuse for the run`() {
        firstRun()
        val stored = history.load().entries.single()
        Files.delete(root.resolve("history").resolve(stored.report))
        launched.clear()
        reports += report(
            mapOf("lib/a.dart" to file("dart", sourceA, mutant("0", 1, "Killed", "0")), "lib/b.dart" to file("dart", sourceB, mutant("1", 1, "Killed", "0"))),
            "second",
        )
        val result = run(workspace(), allFiles.joinToString(","))
        assertEquals(allFiles.joinToString(","), launched.single { it.first() == "run" }[1])
        assertEquals(null, result.reuse)
    }

    private fun stableFirstRun() {
        write("lib/a.dart", sourceA)
        write("lib/b.dart", sourceB)
        write(testPath, "test")
        reports += report(
            mapOf(
                "lib/a.dart" to file("dart", sourceA, mutant("a0", 1, "Killed", "0"), mutant("a1", 2, "Survived")),
                "lib/b.dart" to file("dart", sourceB, mutant("b0", 1, "Killed", "0"), mutant("b1", 2, "Survived")),
            ),
            "first",
        )
        run(workspace(Capability.STABLE_IDS), allFiles.joinToString(","))
    }

    @Test
    fun `with stable ids reused mutants keep their ids and so their keys`() {
        stableFirstRun()
        val first = history.load().entries.single()
        write("lib/b.dart", sourceB + "// edited\n")
        reports += editedB(mutant("b0", 1, "Survived"), mutant("b1", 2, "Killed", "0"))
        val entry = (run(workspace(Capability.STABLE_IDS), allFiles.joinToString(",")).record as RecordResult.Stored).entry
        assertEquals(first.statuses.filterKeys { it.startsWith("id:a") }, entry.statuses.filterKeys { it.startsWith("id:a") })
        assertEquals(4, entry.statuses.size)
    }

    @Test
    fun `with stable ids a mutant id shared with a reused file fails the merge instead of renumbering`() {
        stableFirstRun()
        write("lib/b.dart", sourceB + "// edited\n")
        reports += editedB(mutant("a0", 1, "Survived"), mutant("b1", 2, "Killed", "0"))
        val observer = RecordingObserver()
        val result = run(workspace(Capability.STABLE_IDS), allFiles.joinToString(","), observer)
        assertTrue(result.record is RecordResult.Skipped, result.record.toString())
        assertTrue(observer.warnings.any { "a0" in it }, observer.warnings.toString())
        assertEquals(1, history.load().entries.size)
    }

    @Test
    fun `a reused file the fresh report also holds with mutants fails the merge`() {
        firstRun()
        write("lib/b.dart", sourceB + "// edited\n")
        reports += editedB(mutant("0", 1, "Survived"), extra = mapOf("lib/a.dart" to file("dart", sourceA, mutant("0", 1, "Survived"))))
        val observer = RecordingObserver()
        val result = run(workspace(), allFiles.joinToString(","), observer)
        assertTrue(result.record is RecordResult.Skipped, result.record.toString())
        assertTrue(observer.warnings.any { "lib/a.dart" in it }, observer.warnings.toString())
    }

    @Test
    fun `a reused file the fresh report holds without mutants keeps its earlier results and warns`() {
        firstRun()
        write("lib/b.dart", sourceB + "// edited\n")
        reports += editedB(mutant("0", 1, "Survived"), extra = mapOf("lib/a.dart" to file("dart", sourceA)))
        val observer = RecordingObserver()
        val entry = (run(workspace(), allFiles.joinToString(","), observer).record as RecordResult.Stored).entry
        assertEquals(2, stored(entry)["files"]["lib/a.dart"]["mutants"].size())
        assertTrue(observer.warnings.any { "lib/a.dart" in it }, observer.warnings.toString())
    }
}
