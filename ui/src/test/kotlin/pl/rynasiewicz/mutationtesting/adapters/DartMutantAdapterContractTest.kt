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
import java.nio.file.Files
import java.nio.file.Path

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
        val source = Files.readAllBytes(app.resolve(target))
        val driver = ConfigDriver(
            app,
            target,
            scratch,
            mapOf("tests" to "test/navigation/compass_math_test.dart", "timeout" to "120"),
        )
        try {
            assertTrue(driver.mutatesInPlace)
            assertTrue(Capability.LIVE_EVENTS in driver.capabilities)
            assertFalse(Capability.STABLE_IDS in driver.capabilities || Capability.MUTANT_TARGET in driver.capabilities)
            assertNull(driver.workspace.adapter!!.cleanup)
            assertEquals(listOf(app.resolve(target)), driver.targetFiles)

            val result = ContractSuite().check(driver)
            assertTrue(result.passed) { "${result.findings}\n${driver.output.joinToString("\n")}" }
            assertTrue(Files.readAllBytes(app.resolve(target)).contentEquals(source))
            val report = ConfigJson.read(Files.readString(scratch.resolve("report.json")))
            assertEquals(listOf(target), report["files"].properties().map { it.key })
            assertTrue(driver.output.any { it.startsWith("adapter: ") && " 0 events matched no report mutant" in it }, driver.output.toString())
            // An unmatched report mutant keeps dart_mutant's status, which counts a compile error as Killed.
            assertTrue(driver.output.any { it.startsWith("adapter: ") && " 0 report mutants matched no event" in it }, driver.output.toString())
        } finally {
            Files.write(history, before)
        }
    }
}
