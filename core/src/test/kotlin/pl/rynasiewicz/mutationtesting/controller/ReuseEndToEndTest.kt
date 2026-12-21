package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.Concurrency
import pl.rynasiewicz.mutationtesting.config.EventChannel
import pl.rynasiewicz.mutationtesting.config.OsOverride
import pl.rynasiewicz.mutationtesting.config.Storage
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.history.RecordResult
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.writeText

/**
 * Reuse with the shipped dart_mutant `list_imports` script running for real on a small Dart package: the graph it
 * prints is the one `ImportGraph.parse` reads, so a second unchanged run reuses files instead of re-testing them.
 * Only the mutation `run` is faked. Needs the Dart SDK; without it the test is skipped.
 */
class ReuseEndToEndTest {
    @TempDir
    lateinit var parent: Path

    private val root: Path get() = parent.resolve("app")

    @BeforeEach
    fun createRoot() {
        Files.createDirectories(root)
    }

    private val prefix = "@@ "
    private val launched = mutableListOf<List<String>>()
    private val reports = mutableListOf<String>()
    private val testPath = "test/a_test.dart"
    private val files = listOf("lib/a.dart", "lib/b.dart")
    private val fingerprint = mapOf(Fingerprint.RUN_ARGV to "run")
    private val real = JavaProcessLauncher()

    private val script = Path.of("../adapters/dart_mutant/bin/list_imports.dart").toAbsolutePath().normalize().toString()
    private val importArgs = listOf(script, "--package", "fx", "--workspace", "\${workspaceRoot}")

    private inner class Launcher : ProcessLauncher {
        override fun start(argv: List<String>, env: Map<String, String>, workingDir: Path): AdapterProcess {
            launched += argv
            if (argv.first().startsWith("dart")) return real.start(argv, env, workingDir)
            if (argv.first() == "run") root.resolve("out").also(Files::createDirectories).resolve("report.json").writeText(reports.removeFirst())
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

    private val workspace = Workspace(
        name = "app",
        adapter = Adapter(
            prepare = listOf("prepare"), run = listOf("run", "\${target}"), cleanup = listOf("cleanup"),
            listImports = listOf("dart") + importArgs,
            windows = OsOverride(listImports = listOf("dart.bat") + importArgs),
            events = EventChannel.STDOUT, eventPrefix = prefix, capabilities = listOf(Capability.FILE_TARGET),
        ),
        concurrency = Concurrency(parallelRuns = 1),
    )
    private val commands by lazy { CommandRunner(Launcher(), RunSlots(), NoLock) }
    private val history by lazy { HistoryStore(root.resolve("history"), "app", Storage(reportName = "{runId}.json")) }
    private var clock = 1_000L
    private val observer = RecordingObserver()
    private val hash = { paths: Set<String> -> Watch.hashFiles(root, paths) }

    private fun write(path: String, text: String) {
        root.resolve(path).also { Files.createDirectories(it.parent) }.writeText(text)
    }

    private fun mutant(id: String) =
        """{"id":"$id","mutatorName":"Arithmetic","replacement":"x","status":"Killed",
            "location":{"start":{"line":1,"column":1},"end":{"line":1,"column":4}},"killedBy":["0"]}"""

    private fun report() = """{"schemaVersion":"2","thresholds":{"high":80,"low":60},
        "files":{"lib/a.dart":{"language":"dart","source":"a","mutants":[${mutant("0")}]},
                 "lib/b.dart":{"language":"dart","source":"b","mutants":[${mutant("1")}]}},
        "testFiles":{"$testPath":{"tests":[{"id":"0","name":"t"}]}}}"""

    private fun context() = RunContext(root, mapOf("target" to "lib"), { null }, targetFiles = files.map(root::resolve))

    private fun run(reuse: Boolean): ControllerRun {
        val fileInputs = ReuseInputs.inputs(commands, workspace, context(), observer, files, { setOf(testPath) }, setOf(testPath), hash)
        val current = CurrentInputs(fingerprint = fingerprint, hashFiles = hash)
        return MutationRunController(commands) { clock++ }.run(
            RunSpec(
                workspace, "lib", context(), RunMode.Full(reuse = (if (reuse) ReuseRequest(current, fileInputs) else null), closures = ReuseInputs.closures(fileInputs)),
                fingerprint = RunFingerprint(fingerprint), usedTests = mapOf(testPath to listOf("import")),
            ),
            observer, history,
        )
    }

    private fun writeAt(path: String, text: String) {
        parent.resolve(path).also { Files.createDirectories(it.parent) }.writeText(text)
    }

    private fun fixture() {
        write("lib/a.dart", "import 'package:fx/util.dart';\n")
        write("lib/b.dart", "")
        write("lib/util.dart", "")
        write(testPath, "import 'package:fx/a.dart';\nimport 'helper.dart';\n")
        write("test/helper.dart", "")
    }

    @Test
    fun `a second unchanged run reuses the files from the real import graph`() {
        val probe = runCatching { real.start(listOf(if (System.getProperty("os.name").startsWith("Windows")) "dart.bat" else "dart", "--version"), emptyMap(), root).waitFor(Duration.ofSeconds(60)) }
        assumeTrue(probe.getOrDefault(false), "the Dart SDK is not available")
        assumeTrue(Path.of("../adapters/dart_mutant/.dart_tool/package_config.json").toFile().exists(), "run `dart pub get` in adapters/dart_mutant first")
        fixture()
        reports += report()
        val first = (run(reuse = false).record as RecordResult.Stored).entry
        assertEquals(setOf("lib/a.dart", "lib/b.dart"), first.closureDigests!!.keys)
        assertTrue(first.closureDigests.getValue("lib/a.dart") != first.closureDigests.getValue("lib/b.dart"))
        launched.clear()
        val second = run(reuse = true)
        assertTrue(second.reuse!!.reused > 0, second.reuse.toString())
        assertTrue(launched.none { it.first() == "run" }, launched.toString())
    }

    @Test
    fun `an edit in a path dependency file the importer reaches makes the importer not reused`() {
        val probe = runCatching { real.start(listOf(if (System.getProperty("os.name").startsWith("Windows")) "dart.bat" else "dart", "--version"), emptyMap(), root).waitFor(Duration.ofSeconds(60)) }
        assumeTrue(probe.getOrDefault(false), "the Dart SDK is not available")
        assumeTrue(Path.of("../adapters/dart_mutant/.dart_tool/package_config.json").toFile().exists(), "run `dart pub get` in adapters/dart_mutant first")
        fixture()
        write("pubspec.yaml", "name: fx\ndependencies:\n  dep:\n    path: ../dep\n")
        write("lib/a.dart", "import 'package:dep/x.dart';\n")
        writeAt("dep/pubspec.yaml", "name: dep\n")
        writeAt("dep/lib/x.dart", "")
        reports += report()
        val first = (run(reuse = false).record as RecordResult.Stored).entry
        assertNotNull(first.closureDigests!!["lib/a.dart"])
        writeAt("dep/lib/x.dart", "// edited\n")
        reports += report()
        launched.clear()
        val second = run(reuse = true)
        assertTrue(second.reuse!!.reused < files.size, second.reuse.toString())
        assertTrue(launched.any { it.first() == "run" }, launched.toString())
    }
}
