package pl.rynasiewicz.mutationtesting.controller

/** A process in the tree a run spawned: the adapter, its tool, the tool's test processes. */
interface ProcNode {
    /** Every process below this one, at any depth. */
    fun descendants(): List<ProcNode>
    fun destroy()
}

/**
 * Kills [root] and every process below it. The descendants are listed before anything dies, because
 * a dead parent no longer lists its orphans (on Windows `Process.destroy` kills only the root), and
 * they die first so none is missed. Killing an already dead tree does nothing.
 */
fun killTree(root: ProcNode) {
    val tree = root.descendants()
    tree.forEach { it.destroy() }
    root.destroy()
}

class JavaProcNode(private val handle: ProcessHandle) : ProcNode {
    override fun descendants(): List<ProcNode> = handle.descendants().toList().map(::JavaProcNode)
    override fun destroy() {
        handle.destroyForcibly()
    }
}
