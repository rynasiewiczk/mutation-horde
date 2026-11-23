package pl.rynasiewicz.mutationtesting.controller

/**
 * How many runs each workspace has going. An exclusive run (in place, a single-mutant run, or an adapter
 * whose runs share build output) needs the workspace to itself and keeps every other run out while it goes,
 * whatever `concurrency.parallelRuns` says.
 */
class RunSlots {
    fun interface Slot {
        fun release()
    }

    private val running = mutableMapOf<String, Int>()
    private val exclusives = mutableMapOf<String, Int>()

    /** Whether [workspace] has a run going. */
    @Synchronized
    fun isRunning(workspace: String): Boolean = (running[workspace] ?: 0) > 0

    /** A slot, or null when the workspace is already at its limit. */
    @Synchronized
    fun acquire(workspace: String, exclusive: Boolean, parallelRuns: Int): Slot? {
        if ((exclusives[workspace] ?: 0) > 0) return null
        val limit = if (exclusive) 1 else parallelRuns
        val count = running[workspace] ?: 0
        if (count >= limit) return null
        running[workspace] = count + 1
        if (exclusive) exclusives[workspace] = 1
        var released = false
        return Slot {
            synchronized(this) {
                if (released) return@synchronized
                released = true
                running[workspace] = running.getValue(workspace) - 1
                if (exclusive) exclusives.remove(workspace)
            }
        }
    }
}
