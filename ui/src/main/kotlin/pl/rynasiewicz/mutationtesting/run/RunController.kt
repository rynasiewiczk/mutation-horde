package pl.rynasiewicz.mutationtesting.run

fun interface RunningProcess {
    /** Kills the process and everything it started. */
    fun kill()
}

fun interface RunListener {
    fun finished(exitCode: Int)
}

fun interface Launcher {
    fun start(command: BashCommand, listener: RunListener): RunningProcess
}

/**
 * Allows one run at a time; [onFinished] gets the exit code (from the process thread) once a run
 * ends, cancelled or not.
 */
class RunController(private val launcher: Launcher, private val onFinished: (Int) -> Unit) {
    /** Non-null from the moment a run is accepted until it finishes. */
    private var current: Any? = null
    private var process: RunningProcess? = null

    val isRunning: Boolean
        @Synchronized get() = current != null

    /** False, and nothing started, when a run is already in progress. */
    fun start(command: BashCommand): Boolean {
        val token = Any()
        synchronized(this) {
            if (current != null) return false
            current = token
        }
        val started = try {
            launcher.start(command) { code ->
                synchronized(this) {
                    if (current === token) {
                        current = null
                        process = null
                    }
                }
                onFinished(code)
            }
        } catch (e: Exception) {
            synchronized(this) { current = null }
            throw e
        }
        // The run may already have finished, in which case its slot is gone.
        synchronized(this) { if (current === token) process = started }
        return true
    }

    @Synchronized
    fun cancel() {
        process?.kill()
    }
}

/** A process in the tree a run spawned: bash, dart_mutant, flutter test. */
interface ProcNode {
    fun descendants(): List<ProcNode>
    fun destroy()
}

/** Descendants first, so none is orphaned by its parent's death and missed. */
fun killTree(root: ProcNode) {
    root.descendants().forEach { it.destroy() }
    root.destroy()
}

class JavaProcNode(private val handle: ProcessHandle) : ProcNode {
    override fun descendants(): List<ProcNode> = handle.descendants().toList().map(::JavaProcNode)
    override fun destroy() {
        handle.destroyForcibly()
    }
}
