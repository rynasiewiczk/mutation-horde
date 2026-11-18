package pl.rynasiewicz.mutationtesting.discovery

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class OwnershipTest {
    private data class Ws(val name: String, val depth: Int, val claims: Boolean)

    private fun owner(vararg ws: Ws) = Ownership.owner(ws.toList(), Ws::depth, Ws::claims)?.name

    @Test
    fun `the deepest claiming workspace wins over a deeper one that does not claim the file`() {
        assertEquals("cs", owner(Ws("cs", 0, true), Ws("dart", 2, false)))
    }

    @Test
    fun `among claiming workspaces the deepest wins`() {
        assertEquals("inner", owner(Ws("outer", 0, true), Ws("inner", 1, true)))
    }

    @Test
    fun `a path no workspace claims goes to the deepest root`() {
        assertEquals("inner", owner(Ws("outer", 0, false), Ws("inner", 1, false)))
    }

    @Test
    fun `no enclosing workspace owns nothing`() {
        assertNull(owner())
    }
}
