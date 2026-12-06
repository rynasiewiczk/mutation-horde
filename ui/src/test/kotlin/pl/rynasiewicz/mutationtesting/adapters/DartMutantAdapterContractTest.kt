package pl.rynasiewicz.mutationtesting.adapters

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.protocol.ContractSuite
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

/** Runs real dart_mutant through `mobile/app`'s committed config; slow, so it runs as `./gradlew adapterContractTest`. */
@Tag("adapter")
class DartMutantAdapterContractTest {
    @TempDir
    lateinit var scratch: Path

    private val app: Path = Path.of("../../..").toAbsolutePath().normalize()
    private val target = "lib/navigation/compass_math.dart"

    @Test
    fun `the committed config passes the contract suite on one app file`() {
        // The committed run appends to HISTORY.md; this test's row must not land there.
        val history = app.resolve("tool/mutation/HISTORY.md")
        val before = Files.readAllBytes(history)
        val tree = treeDigest()
        val driver = ConfigDriver(
            app,
            target,
            scratch,
            mapOf("tests" to "test/navigation/compass_math_test.dart", "timeout" to "120", "jobs" to "1"),
            workspaceName = "app",
        )
        try {
            // Mutants live in shard worktrees, so the controller needs no snapshot/restore guard.
            assertFalse(driver.mutatesInPlace)
            assertTrue(Capability.LIVE_EVENTS in driver.capabilities)
            assertFalse(Capability.STABLE_IDS in driver.capabilities)
            assertTrue(Capability.MUTANT_TARGET in driver.capabilities)
            assertNull(driver.workspace.adapter!!.cleanup)
            assertEquals(listOf(app.resolve(target)), driver.targetFiles)

            val result = ContractSuite().check(driver)
            assertTrue(result.passed) { "${result.findings}\n${driver.output.joinToString("\n")}" }
            assertEquals(tree, treeDigest(), "the real tree's lib/ and test/ changed during the run")
            val report = ConfigJson.read(Files.readString(scratch.resolve("report.json")))
            assertEquals(listOf(target), report["files"].properties().map { it.key })
            assertTrue(driver.output.any { "$target: " in it && " 0 unmatched events" in it }, driver.output.toString())
            // An unmatched report mutant keeps dart_mutant's status, which counts a compile error as Killed.
            assertTrue(driver.output.any { "$target: " in it && " 0 unmatched mutants" in it }, driver.output.toString())
        } finally {
            Files.write(history, before)
        }
    }

    @Test
    fun `two shards run concurrently and merge every file once`() {
        // Two files so both shards take one: concurrent pub get and native builds across worktrees.
        val files = listOf(target, "lib/navigation/external_maps_uris.dart")
        val history = app.resolve("tool/mutation/HISTORY.md")
        val before = Files.readAllBytes(history)
        val tree = treeDigest()
        val driver = ConfigDriver(
            app,
            files.joinToString(","),
            scratch,
            mapOf(
                "tests" to "test/navigation/compass_math_test.dart;test/navigation/external_maps_uris_test.dart",
                "timeout" to "120",
                "jobs" to "2",
            ),
            workspaceName = "app",
        )
        try {
            val result = ContractSuite().check(driver)
            assertTrue(result.passed) { "${result.findings}\n${driver.output.joinToString("\n")}" }
            assertEquals(tree, treeDigest(), "the real tree's lib/ and test/ changed during the run")
            assertTrue(driver.output.any { "over 2 shards" in it }, driver.output.toString())
            assertFalse(
                driver.output.any { "being used by another process" in it || "LNK1104" in it },
                "an inter-shard file lock failed a build:\n${driver.output.joinToString("\n")}",
            )
            val report = ConfigJson.read(Files.readString(scratch.resolve("report.json")))
            val why = "failedFiles=${report["failedFiles"]}\n${driver.output.joinToString("\n")}"
            assertTrue(report["failedFiles"].isEmpty, why)
            assertEquals(files.sorted(), report["files"].properties().map { it.key }.sorted(), why)
        } finally {
            Files.write(history, before)
        }
    }

    @Test
    fun `a run is refused while another holds the shard lock`() {
        val history = app.resolve("tool/mutation/HISTORY.md")
        val before = Files.readAllBytes(history)
        val tree = treeDigest()
        val driver = ConfigDriver(
            app,
            target,
            scratch,
            mapOf("tests" to "test/navigation/compass_math_test.dart", "timeout" to "120", "jobs" to "1"),
            workspaceName = "app",
        )
        // Same file and byte the Dart ShardLock locks: both sides use LockFileEx / fcntl.
        val lockFile = gitCommonDir().resolve(".mutation-shards.lock")
        try {
            FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
                val held = channel.tryLock(LOCK_OFFSET, 1, false)
                checkNotNull(held) { "the shard lock is already held; is another mutation run active?" }
                val run = driver.run()
                assertTrue(run.exitCode != 0, driver.output.toString())
                assertTrue(driver.output.any { "is locked by" in it }, driver.output.toString())
                // The refused run still ends with the failed-run report, so a live consumer is not left waiting.
                val report = ConfigJson.read(Files.readString(scratch.resolve("report.json")))
                assertEquals(listOf(target), report["failedFiles"].properties().map { it.key })
                assertTrue("is locked by" in report["failedFiles"][target].asText(), report.toString())
                assertTrue(report["files"]?.properties().orEmpty().all { it.value["mutants"]?.isEmpty ?: true }, report.toString())
            }
            assertEquals(tree, treeDigest())
        } finally {
            Files.write(history, before)
        }
    }

    private fun gitCommonDir(): Path {
        val p = ProcessBuilder("git", "rev-parse", "--path-format=absolute", "--git-common-dir")
            .directory(app.toFile()).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        check(p.waitFor() == 0) { "git rev-parse failed" }
        return Path.of(out)
    }

    /** Path -> SHA-256 of every file under the app's lib/ and test/. */
    private fun treeDigest(): Map<String, String> = listOf("lib", "test").flatMap { dir ->
        Files.walk(app.resolve(dir)).use { s -> s.filter { it.isRegularFile() }.toList() }
    }.associate { file ->
        file.relativeTo(app).toString().replace('\\', '/') to
            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)).joinToString("") { "%02x".format(it) }
    }

    private companion object {
        /** ShardLock's locked byte, past any pid text. */
        const val LOCK_OFFSET = 1L shl 20
    }
}
