package pl.rynasiewicz.mutationtesting.integration

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * A fresh project directory per scenario. The path holds a space on purpose: it catches unquoted paths in the
 * wizard, the adapter launch and the reports. Never shared between scenarios (ADR 0034).
 */
object FixtureCopy {
    /** An empty project directory. */
    fun empty(name: String): Path = Files.createTempDirectory("mutation it $name ")

    /** A copy of `src/integrationTest/resources/fixtures/<fixture>`. */
    fun of(fixture: String): Path {
        val source = Path.of(requireNotNull(System.getProperty("integration.fixtures.dir")) { "integration.fixtures.dir not set" }, fixture)
        require(Files.isDirectory(source)) { "fixture not found: $source" }
        val target = empty(fixture)
        Files.walk(source).use { paths ->
            paths.forEach { p ->
                val dest = target.resolve(source.relativize(p).toString())
                if (Files.isDirectory(p)) Files.createDirectories(dest) else Files.copy(p, dest, StandardCopyOption.REPLACE_EXISTING)
            }
        }
        return target
    }
}
