package pl.rynasiewicz.mutationtesting.integration

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * ADR 0034: Starter and Driver belong to the `integrationTest` source set only. `adapterContractTest`
 * reuses this task's classpath, so one check covers both.
 */
class StarterIsolationTest {
    @Test
    fun `the test runtime classpath holds no ide-starter or driver artifact`() {
        val offenders = System.getProperty("java.class.path").split(File.pathSeparator)
            .filter { entry -> FORBIDDEN.any { entry.contains(it, ignoreCase = true) } }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun `no integration scenario is compiled into the test classes`() {
        val leaked = runCatching { Class.forName("pl.rynasiewicz.mutationtesting.integration.PluginLoadsInRealIdeTest") }
        assertTrue(leaked.isFailure, "integration scenarios must not be on the test classpath")
    }

    private companion object {
        val FORBIDDEN = listOf("ide-starter", "driver-client", "driver-sdk", "driver-model")
    }
}
