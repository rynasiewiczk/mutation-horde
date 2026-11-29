package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.Staleness
import pl.rynasiewicz.mutationtesting.report.ScoreLevel

class FolderCheckTest {
    private fun file(level: ScoreLevel?) = ExplorerTarget("lib/a.dart", Staleness.FRESH, ScoreLabel("-", level), emptyList(), null)

    private fun folder(vararg children: ExplorerNode) =
        ExplorerFolder("lib/x", Staleness.FRESH, ScoreLabel("-", null), emptyList(), null, children.toList())

    @Test
    fun `all high is high`() = assertEquals(ScoreLevel.HIGH, FolderCheck.level(folder(file(ScoreLevel.HIGH), file(ScoreLevel.HIGH))))

    @Test
    fun `a warning and no low is warning`() =
        assertEquals(ScoreLevel.WARNING, FolderCheck.level(folder(file(ScoreLevel.HIGH), file(ScoreLevel.WARNING))))

    @Test
    fun `a low or unscored file gives no check`() {
        assertNull(FolderCheck.level(folder(file(ScoreLevel.HIGH), file(ScoreLevel.LOW))))
        assertNull(FolderCheck.level(folder(file(ScoreLevel.HIGH), file(null))))
    }

    @Test
    fun `nested folders are included and an empty folder gives no check`() {
        assertEquals(ScoreLevel.WARNING, FolderCheck.level(folder(file(ScoreLevel.HIGH), folder(file(ScoreLevel.WARNING)))))
        assertNull(FolderCheck.level(folder()))
    }
}
