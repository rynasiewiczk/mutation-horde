package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.discovery.DiscoveredTarget
import pl.rynasiewicz.mutationtesting.discovery.Discovery
import pl.rynasiewicz.mutationtesting.discovery.RelatedTest
import pl.rynasiewicz.mutationtesting.runconfig.RunRequest

class ExplorerRunSettingsTest {
    private val discovery = Discovery(
        listOf(
            DiscoveredTarget(
                "lib/a.dart",
                listOf(RelatedTest("test/a_test.dart", listOf("naming:dart")), RelatedTest("test/b_test.dart", listOf("naming:dart"))),
            ),
            DiscoveredTarget("lib/none.dart", emptyList()),
        ),
        emptyList(),
        listOf("test/a_test.dart", "test/b_test.dart"),
    )

    @Test
    fun `nothing unticked leaves the tests to discovery`() {
        val settings = requireNotNull(ExplorerRunSettings.settings("app", "lib/a.dart", discovery, emptySet()))
        assertEquals("lib/a.dart", settings.target)
        assertNull(settings.tests)
        assertNotEquals(true, settings.testsRestricted)
    }

    @Test
    fun `unticking some passes the rest as a restricted selection`() {
        val settings = requireNotNull(ExplorerRunSettings.settings("app", "lib/a.dart", discovery, setOf("test/b_test.dart")))
        assertEquals("test/a_test.dart", settings.tests)
        assertEquals(true, settings.testsRestricted)
        assertTrue(RunRequest.TESTS_SEPARATOR !in settings.tests.orEmpty())
    }

    @Test
    fun `no related test, or every one unticked, gives no run`() {
        assertNull(ExplorerRunSettings.settings("app", "lib/none.dart", discovery, emptySet()))
        assertNull(ExplorerRunSettings.settings("app", "lib/a.dart", discovery, setOf("test/a_test.dart", "test/b_test.dart")))
    }

    @Test
    fun `no node needing a run gives no stale run`() {
        assertNull(ExplorerRunSettings.staleSettings("app", emptyList()))
    }
}
