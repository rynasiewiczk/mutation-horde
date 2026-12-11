package pl.rynasiewicz.mutationtesting.integration

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * ADR 0034: Starter and Driver belong to the `testUi` source set only. The build also checks both the `test` and
 * the `adapterContractTest` classpath before they run (`ui/build.gradle.kts`); this is the runtime view of `test`.
 */
class StarterIsolationTest {
    private val classpath = System.getProperty("java.class.path").split(File.pathSeparator)

    @Test
    fun `the scan sees the real test classpath`() {
        assertTrue(classpath.any { it.contains("junit-jupiter") }, "java.class.path is not the Gradle test classpath")
    }

    @Test
    fun `the test runtime classpath holds no ide-starter or driver artifact`() {
        val offenders = classpath.filter { entry -> FORBIDDEN.any { entry.contains(it, ignoreCase = true) } }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun `no testUi output is on the test classpath`() {
        val leaked = classpath.filter { it.replace('\\', '/').contains("/testUi") }
        assertEquals(emptyList<String>(), leaked)
    }

    private companion object {
        val FORBIDDEN = listOf("ide-starter", "driver-client", "driver-sdk", "driver-model")
    }
}
