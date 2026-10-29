package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A process in a fake tree; a dead process no longer lists its children, as on a real OS. */
class FakeNode(val name: String, private val kids: List<FakeNode> = emptyList()) : ProcNode {
    var alive = true
        private set
    var destroyCalls = 0
        private set

    override fun descendants(): List<ProcNode> = if (alive) kids.flatMap { listOf(it) + it.descendants() } else emptyList()

    override fun destroy() {
        destroyCalls++
        alive = false
    }

    fun all(): List<FakeNode> = listOf(this) + kids.flatMap { it.all() }
}

class ProcessTreeTest {
    @Test
    fun `killTree kills children and grandchildren`() {
        val root = FakeNode("adapter", listOf(FakeNode("tool", listOf(FakeNode("test1"), FakeNode("test2"))), FakeNode("watcher")))
        killTree(root)
        assertEquals(emptyList<String>(), root.all().filter { it.alive }.map { it.name })
    }

    @Test
    fun `killTree lists the tree before killing the root, so orphans are not missed`() {
        val grandchild = FakeNode("flutter_tester")
        val root = FakeNode("bash", listOf(FakeNode("dart_mutant", listOf(grandchild))))
        killTree(root)
        assertTrue(!grandchild.alive)
    }

    @Test
    fun `killTree on a dead tree does nothing harmful`() {
        val root = FakeNode("adapter", listOf(FakeNode("tool")))
        killTree(root)
        killTree(root)
        assertTrue(root.all().none { it.alive })
    }

    @Test
    fun `killTree leaves processes outside the tree alive`() {
        val outside = FakeNode("ide")
        killTree(FakeNode("adapter", listOf(FakeNode("tool"))))
        assertTrue(outside.alive)
        assertEquals(0, outside.destroyCalls)
    }
}
