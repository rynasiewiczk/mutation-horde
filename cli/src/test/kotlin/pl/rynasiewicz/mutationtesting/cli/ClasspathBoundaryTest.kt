package pl.rynasiewicz.mutationtesting.cli

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** The cli is built on core only; no IntelliJ Platform artifact reaches its runtime classpath (ADR 0029). */
class ClasspathBoundaryTest {
    private val classpath = System.getProperty("cli.runtimeClasspath").split(File.pathSeparator).filter { it.isNotBlank() }

    @Test
    fun `the cli depends on the core project and on no other project`() {
        assertEquals(listOf(":core"), System.getProperty("cli.projectDependencies").split(",").filter { it.isNotBlank() })
    }

    @Test
    fun `the cli runtime classpath carries core`() {
        assertTrue(classpath.any { it.startsWith("core") }, "core is missing from $classpath")
    }

    @Test
    fun `the cli runtime classpath has no IntelliJ Platform artifact`() {
        val platform = classpath.filter { name ->
            name.startsWith("ideaIC") || name.startsWith("ideaIU") || name.contains("intellij", ignoreCase = true) ||
                name.startsWith("platform-") || name.startsWith("app-client") || name.startsWith("util-") || name.startsWith("core-impl")
        }
        assertEquals(emptyList<String>(), platform)
    }

    @Test
    fun `the cli classpath does not include the ui module`() {
        assertTrue(classpath.none { it.startsWith("ui") }, "ui is on $classpath")
    }
}
