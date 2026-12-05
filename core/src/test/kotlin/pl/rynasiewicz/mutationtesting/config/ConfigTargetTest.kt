package pl.rynasiewicz.mutationtesting.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ConfigTargetTest {
    @TempDir
    lateinit var project: Path

    private fun located(line: Int?) = LocatedError("/workspaces", "required", line?.let { FileLocation(project.resolve(ConfigFiles.COMMITTED), it, 1) })

    @Test
    fun `open config targets the lowest line, not the reported order`() {
        assertEquals(FileLocation(project.resolve(ConfigFiles.COMMITTED), 3, 1), ConfigTarget.of(project, listOf(located(9), located(null), located(3), located(5))))
    }

    @Test
    fun `an error with no known line opens the committed file at the top`() {
        assertEquals(FileLocation(project.resolve(ConfigFiles.COMMITTED), 1, 1), ConfigTarget.of(project, listOf(located(null))))
    }
}
