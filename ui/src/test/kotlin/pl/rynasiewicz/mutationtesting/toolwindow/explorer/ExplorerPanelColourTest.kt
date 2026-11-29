package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class ExplorerPanelColourTest {
    @Test
    fun `the panel uses no raw JBColor green, orange or red`() {
        val panel = Files.readString(Path.of("src/main/kotlin/pl/rynasiewicz/mutationtesting/toolwindow/explorer/ExplorerPanel.kt"))
        assertFalse(Regex("""JBColor\.(GREEN|ORANGE|RED)""").containsMatchIn(panel))
    }
}
