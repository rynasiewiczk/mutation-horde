package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration

/** A process in a fake tree; a dead process no longer lists its children, as on a real OS. */
class FakeNode(
    val name: String,
    kids: List<FakeNode> = emptyList(),
    /** Ignores a graceful destroy; only a forced one kills it. */
    private val stubborn: Boolean = false,
    private val log: MutableList<String>? = null,
    /** Started as a new child when this process is asked to end, as a winding-down tool might. */
    private val spawnOnDestroy: FakeNode? = null,
) : ProcNode {
    private val kids = kids.toMutableList()

    var alive = true
        private set
    var destroyCalls = 0
        private set

    override fun descendants(): List<ProcNode> = if (alive) kids.flatMap { listOf(it) + it.descendants() } else emptyList()

    override fun isAlive() = alive

    override fun destroy() {
        destroyCalls++
        log?.add("term $name")
        spawnOnDestroy?.takeIf { it !in kids }?.let { kids += it }
        if (!stubborn) alive = false
    }

    override fun destroyForcibly() {
        destroyCalls++
        log?.add("kill $name")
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
    fun `killTree kills a grandchild started while the tree winds down`() {
        val late = FakeNode("flutter_tester", stubborn = true)
        val root = FakeNode("adapter", listOf(FakeNode("flutter", stubborn = true, spawnOnDestroy = late)))
        killTree(root, grace = Duration.ofMillis(100)) {}
        assertTrue(!late.alive)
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

    @Test
    fun `killTree asks children before the parent, then forces the stubborn ones after the grace period`() {
        val log = mutableListOf<String>()
        val slept = mutableListOf<Duration>()
        val root = FakeNode("adapter", listOf(FakeNode("tester", stubborn = true, log = log)), stubborn = true, log = log)
        killTree(root, grace = Duration.ofSeconds(2)) { slept += it }
        assertEquals(listOf("term tester", "term adapter", "kill tester", "kill adapter"), log)
        assertEquals(Duration.ofSeconds(2), slept.fold(Duration.ZERO, Duration::plus))
        assertTrue(root.all().none { it.alive })
    }

    @Test
    fun `killTree does not wait when every process ends on the graceful request`() {
        val slept = mutableListOf<Duration>()
        val root = FakeNode("adapter", listOf(FakeNode("tool")))
        killTree(root, grace = Duration.ofSeconds(2)) { slept += it }
        assertTrue(slept.isEmpty())
    }
}

