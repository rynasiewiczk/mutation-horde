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
 * children before parent. Killing an already dead tree does nothing.
 */
fun killTree(root: ProcNode, grace: Duration = KILL_GRACE, sleep: (Duration) -> Unit = { Thread.sleep(it.toMillis()) }) {
    val tree = root.descendants() + root
    tree.forEach { it.destroy() }
    var waited = Duration.ZERO
    while (waited < grace && tree.any { it.isAlive() }) {
        val step = KILL_POLL.coerceAtMost(grace - waited)
        sleep(step)
        waited += step
    }
    tree.filter { it.isAlive() }.forEach { it.destroyForcibly() }
}

/** How long a killed tree gets to end on its own before it is killed forcibly. */
val KILL_GRACE: Duration = Duration.ofSeconds(3)
private val KILL_POLL: Duration = Duration.ofMillis(50)

class JavaProcNode(private val handle: ProcessHandle) : ProcNode {
    override fun descendants(): List<ProcNode> = handle.descendants().toList().map(::JavaProcNode)
    override fun isAlive() = handle.isAlive
    override fun destroy() {
        handle.destroy()
    }
    override fun destroyForcibly() {
        handle.destroyForcibly()
    }
}
