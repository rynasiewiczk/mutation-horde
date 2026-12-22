package pl.rynasiewicz.mutationtesting.adapters

import pl.rynasiewicz.mutationtesting.contract.ContractGate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.protocol.ContractSuite
import pl.rynasiewicz.mutationtesting.wizard.AdapterDescriptors
import pl.rynasiewicz.mutationtesting.wizard.AdapterExtraction
import pl.rynasiewicz.mutationtesting.wizard.ExtractionResult
import pl.rynasiewicz.mutationtesting.wizard.Prerequisite
import pl.rynasiewicz.mutationtesting.wizard.PrerequisiteCheck
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

/**
 * Runs real dart_mutant through the `validation/dart` fixture's committed config, on a scratch git copy of the
 * fixture with the bundled adapter extracted, as the validation driver prepares it. Slow, so it runs as
 * `./gradlew adapterContractTest`. Skipped, naming the tool, when `dart_mutant` or `flutter` is not installed.
 */
@Tag("adapter")
class DartMutantAdapterContractTest {
    @TempDir
    lateinit var scratch: Path

    private val fixture: Path = Path.of("../validation/dart").toAbsolutePath().normalize()
    private val descriptor = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }
    private lateinit var workspace: Path
    private lateinit var runDir: Path
    private val target = "lib/pricing.dart"
    private val targetTest = "test/pricing_test.dart"

    @BeforeEach
    fun setUp() {
        ContractGate.assumeSelected("dart_mutant")
        // dart_mutant names its shard folder after the first 16 characters of the repo folder (on Windows
        // `<drive>:/mshards/<name>`): a per-run name keeps a stale shard of an earlier, deleted copy from colliding.
        workspace = scratch.resolve("ct${java.lang.Long.toString(System.nanoTime(), 36).takeLast(6)}-shop")
        runDir = Files.createDirectories(scratch.resolve("run"))
        val tools = PrerequisiteCheck.check(descriptor, fixture).filter { it.prerequisite is Prerequisite.Tool }
        fun shown(results: List<PrerequisiteCheck.Result>) =
            results.joinToString("; ") { "${(it.prerequisite as Prerequisite.Tool).command.first()}: ${it.detail}" }
        tools.filter { it.status == PrerequisiteCheck.Status.TOO_OLD }.takeIf { it.isNotEmpty() }?.let { fail<Unit>("too old: ${shown(it)}") }
        val missing = tools.filter { it.status == PrerequisiteCheck.Status.MISSING }
        assumeTrue(missing.isEmpty()) { "dart_mutant contract test skipped, not installed: ${shown(missing)}" }

        for (rel in FIXTURE_FILES) copy(fixture.resolve(rel), workspace.resolve(rel))
        assertInstanceOf(ExtractionResult.Extracted::class.java, AdapterExtraction.extract(workspace, descriptor))
        // Shards are git worktrees of the workspace's repository; `.mutation/` is ignored by the fixture's .gitignore.
        git("init", "-q")
        git("config", "user.email", "contract@example.invalid")
        git("config", "user.name", "contract")
        git("add", "-A")
        git("commit", "-q", "-m", "fixture")
        for (argv in descriptor.verifySetup(workspace)) assertEquals(0, exec(argv), "setup $argv failed")
    }

    /** Shards outside [scratch] (Windows) are this run's own: removed so runs do not pile up under `mshards`. */
    @AfterEach
    fun removeShards() {
        if (!::workspace.isInitialized) return
        val name = workspace.fileName.toString().take(16)
        val drive = workspace.root?.toString()?.trimEnd('\\', '/') ?: return
        Path.of("$drive/mshards/$name").toFile().takeIf { it.isDirectory }?.deleteRecursively()
    }

    @Test
    fun `the committed config passes the contract suite on one fixture file`() {
        val tree = treeDigest()
        val driver = ConfigDriver(workspace, target, runDir, mapOf("tests" to targetTest, "timeout" to "120", "jobs" to "1"))
        // Mutants live in shard worktrees, so the controller needs no snapshot/restore guard.
        assertFalse(driver.mutatesInPlace)
        assertTrue(Capability.LIVE_EVENTS in driver.capabilities)
        assertFalse(Capability.STABLE_IDS in driver.capabilities)
        assertTrue(Capability.MUTANT_TARGET in driver.capabilities)
        assertNull(driver.workspace.adapter!!.cleanup)
        assertEquals(listOf(workspace.resolve(target)), driver.targetFiles)

        val result = ContractSuite().check(driver)

        assertTrue(result.passed) { "${result.findings}\n${driver.output.joinToString("\n")}" }
        assertEquals(tree, treeDigest(), "the real tree's lib/ and test/ changed during the run")
        val report = ConfigJson.read(Files.readString(runDir.resolve("report.json")))
        assertEquals(listOf(target), report["files"].properties().map { it.key })
        assertTrue(driver.output.any { "$target: " in it && " 0 unmatched events" in it }, driver.output.toString())
        // An unmatched report mutant keeps dart_mutant's status, which counts a compile error as Killed.
        assertTrue(driver.output.any { "$target: " in it && " 0 unmatched mutants" in it }, driver.output.toString())
        assertNoHistory()
    }

    @Test
    fun `two shards run concurrently and merge every file once`() {
        // Two files so both shards take one: concurrent pub get and native builds across worktrees.
        val files = listOf(target, "lib/discount.dart")
        val tree = treeDigest()
        val driver = ConfigDriver(
            workspace,
            files.joinToString(","),
            runDir,
            mapOf("tests" to "$targetTest;test/discount_test.dart", "timeout" to "120", "jobs" to "2"),
        )

        val result = ContractSuite().check(driver)

        assertTrue(result.passed) { "${result.findings}\n${driver.output.joinToString("\n")}" }
        assertEquals(tree, treeDigest(), "the real tree's lib/ and test/ changed during the run")
        assertTrue(driver.output.any { "over 2 shards" in it }, driver.output.toString())
        assertFalse(
            driver.output.any { "being used by another process" in it || "LNK1104" in it },
            "an inter-shard file lock failed a build:\n${driver.output.joinToString("\n")}",
        )
        val report = ConfigJson.read(Files.readString(runDir.resolve("report.json")))
        val why = "failedFiles=${report["failedFiles"]}\n${driver.output.joinToString("\n")}"
        assertTrue(report["failedFiles"].isEmpty, why)
        assertEquals(files.sorted(), report["files"].properties().map { it.key }.sorted(), why)
        assertNoHistory()
    }

    @Test
    fun `a run is refused while another holds the shard lock`() {
        val tree = treeDigest()
        val driver = ConfigDriver(workspace, target, runDir, mapOf("tests" to targetTest, "timeout" to "120", "jobs" to "1"))
        // Same file and byte the Dart ShardLock locks: both sides use LockFileEx / fcntl.
        val lockFile = gitCommonDir().resolve(".mutation-shards.lock")
        FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            val held = channel.tryLock(LOCK_OFFSET, 1, false)
            checkNotNull(held) { "the shard lock is already held; is another mutation run active?" }
            val run = driver.run()
            assertTrue(run.exitCode != 0, driver.output.toString())
            assertTrue(driver.output.any { "is locked by" in it }, driver.output.toString())
            // The refused run still ends with the failed-run report, so a live consumer is not left waiting.
            val report = ConfigJson.read(Files.readString(runDir.resolve("report.json")))
            assertEquals(listOf(target), report["failedFiles"].properties().map { it.key })
            assertTrue("is locked by" in report["failedFiles"][target].asText(), report.toString())
            assertTrue(report["files"]?.properties().orEmpty().all { it.value["mutants"]?.isEmpty ?: true }, report.toString())
        }
        assertEquals(tree, treeDigest())
    }

    /** The fixture's config passes no `--history`, so a run leaves no history table anywhere in the workspace. */
    private fun assertNoHistory() {
        val found = Files.walk(workspace).use { s -> s.filter { it.fileName.toString() == "HISTORY.md" }.toList() }
        assertEquals(emptyList<Path>(), found)
    }

    private fun copy(from: Path, to: Path) {
        Files.walk(from).use { paths ->
            paths.forEach { src ->
                val dst = to.resolve(from.relativize(src).toString())
                if (Files.isDirectory(src)) Files.createDirectories(dst) else Files.createDirectories(dst.parent).also { Files.copy(src, dst) }
            }
        }
    }

    private fun exec(argv: List<String>, dir: Path = workspace): Int {
        val process = ProcessBuilder(argv).directory(dir.toFile()).redirectErrorStream(true).start()
        process.inputStream.bufferedReader().readText()
        check(process.waitFor(10, TimeUnit.MINUTES)) { "$argv did not finish" }
        return process.exitValue()
    }

    private fun git(vararg args: String) = assertEquals(0, exec(listOf("git", *args)), "git ${args.joinToString(" ")} failed")

    private fun gitCommonDir(): Path {
        val p = ProcessBuilder("git", "rev-parse", "--path-format=absolute", "--git-common-dir")
            .directory(workspace.toFile()).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        check(p.waitFor() == 0) { "git rev-parse failed" }
        return Path.of(out)
    }

    /** Path -> SHA-256 of every file under the workspace's lib/ and test/. */
    private fun treeDigest(): Map<String, String> = listOf("lib", "test").flatMap { dir ->
        Files.walk(workspace.resolve(dir)).use { s -> s.filter { it.isRegularFile() }.toList() }
    }.associate { file ->
        file.relativeTo(workspace).toString().replace('\\', '/') to
            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)).joinToString("") { "%02x".format(it) }
    }

    private companion object {
        /** ShardLock's locked byte, past any pid text. */
        const val LOCK_OFFSET = 1L shl 20

        /** What a run needs from the fixture; the scenario patches, oracles and toggles stay behind. */
        val FIXTURE_FILES = listOf("lib", "test", "pubspec.yaml", "pubspec.lock", ".gitignore", ConfigFiles.COMMITTED, "mutation-ignore.json")
    }
}
