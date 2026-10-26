package pl.rynasiewicz.mutationtesting.toolwindow

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.model.Survivor
import java.nio.file.Path

class SurvivorsTest {
    private fun s(file: String, line: Int, column: Int = 1) = Survivor(file, line, column, "M", "r", "d")

    @Test
    fun `grouped by file, files and lines in order`() {
        val groups = groupSurvivors(
            listOf(s("lib/b.dart", 9), s("lib/a.dart", 30), s("lib/b.dart", 2), s("lib/a.dart", 4, 7), s("lib/a.dart", 4, 2)),
        )
        assertEquals(listOf("lib/a.dart", "lib/b.dart"), groups.map { it.file })
        assertEquals(listOf(4 to 2, 4 to 7, 30 to 1), groups[0].survivors.map { it.line to it.column })
        assertEquals(listOf(2, 9), groups[1].survivors.map { it.line })
    }

    @Test
    fun `no survivors, no groups`() {
        assertEquals(emptyList<SurvivorGroup>(), groupSurvivors(emptyList()))
    }

    @Test
    fun `file resolved against the app root`() {
        assertEquals(Path.of("C:/repo/mobile/app/lib/x/y.dart"), survivorPath(Path.of("C:/repo/mobile/app"), "lib/x/y.dart"))
    }

    @Test
    fun `editor position is zero based`() {
        assertEquals(11 to 2, editorPosition(s("lib/a.dart", 12, 3)))
        assertEquals(0 to 0, editorPosition(s("lib/a.dart", 0, 0)))
    }

    @Test
    fun `survivor label`() {
        assertEquals("12:3  ArithmeticOperator -> -", survivorLabel(Survivor("lib/a.dart", 12, 3, "ArithmeticOperator", "-", "d")))
    }
}
