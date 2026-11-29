package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DismissedStoreTest {
    private var saved: List<String> = emptyList()
    private val store = DismissedStore({ saved }, { saved = it })

    @Test
    fun `clear empties the persisted list`() {
        store.add(listOf("app|a|h1", "app|b|h2"))
        store.clear()
        assertEquals(emptyList<String>(), saved)
    }

    @Test
    fun `badges reappear without a restart because the next read finds no keys`() {
        store.add(listOf("app|a|h1"))
        assertEquals(setOf("a|h1"), store.forWorkspace("app"))
        store.clear()
        assertEquals(emptySet<String>(), store.forWorkspace("app"))
    }

    @Test
    fun `isEmpty drives the Restore action's enabled state`() {
        assertTrue(store.isEmpty())
        store.add(listOf("app|a|h1"))
        assertFalse(store.isEmpty())
        store.clear()
        assertTrue(store.isEmpty())
    }

    @Test
    fun `add dedupes and caps the list`() {
        store.add(listOf("app|a|h1", "app|a|h1"))
        assertEquals(1, saved.size)
        store.add((1..DismissedStore.MAX + 5).map { "app|k|$it" })
        assertEquals(DismissedStore.MAX, saved.size)
    }

    @Test
    fun `entries of another workspace are not returned`() {
        store.add(listOf("web|a|h1"))
        assertEquals(emptySet<String>(), store.forWorkspace("app"))
    }
}
