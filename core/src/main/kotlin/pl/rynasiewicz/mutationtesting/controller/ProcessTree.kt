package pl.rynasiewicz.mutationtesting.controller

import java.time.Duration

/** A process in the tree a run spawned: the adapter, its tool, the tool's test processes. */
interface ProcNode {
    /** Every process below this one, at any depth. */
    fun descendants(): List<ProcNode>
    fun isAlive(): Boolean

    /** Asks the process to end; on Windows this already terminates it. */
    fun destroy()
    fun destroyForcibly()
}

/**
 * Kills [root] and every process below it. The descendants are listed before anything dies, because
 * a dead parent no longer lists its orphans (on Windows `Process.destroy` kills only the root), and
 * they are asked first so none is missed. Whatever is still alive after [grace] is killed forcibly,
 * children before parent. Every still-alive process is listed again before each forcible pass, so a
 * child started while the tree winds down is killed too; this repeats until none is alive or
 * [KILL_ROUNDS] passes have run. Killing an already dead tree does nothing.
 */
fun killTree(root: ProcNode, grace: Duration = KILL_GRACE, sleep: (Duration) -> Unit = { Thread.sleep(it.toMillis()) }) {
    val known = LinkedHashSet<ProcNode>()
    fun discover(): List<ProcNode> {
        val listers = known.filter { it.isAlive() } + root
        return (listers.flatMap { it.descendants() } + root).filter { known.add(it) }
    }
    discover().forEach { it.destroy() }
    var waited = Duration.ZERO
    while (waited < grace && known.any { it.isAlive() }) {
        val step = KILL_POLL.coerceAtMost(grace - waited)
        sleep(step)
        waited += step
    }
    repeat(KILL_ROUNDS) {
        discover().forEach { it.destroy() }
        val alive = known.filter { it.isAlive() }
        if (alive.isEmpty()) return
        alive.forEach { it.destroyForcibly() }
    }
}

/** How long a killed tree gets to end on its own before it is killed forcibly. */
val KILL_GRACE: Duration = Duration.ofSeconds(3)
/** Forcible passes before a tree that keeps spawning is given up on. */
const val KILL_ROUNDS = 5
private val KILL_POLL: Duration = Duration.ofMillis(50)

/** Equal per process, so a re-listed process is recognised. */
data class JavaProcNode(private val handle: ProcessHandle) : ProcNode {
    override fun descendants(): List<ProcNode> = handle.descendants().toList().map(::JavaProcNode)
    override fun isAlive() = handle.isAlive
    override fun destroy() {
        handle.destroy()
    }
    override fun destroyForcibly() {
        handle.destroyForcibly()
    }
}
