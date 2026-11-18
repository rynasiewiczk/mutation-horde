package pl.rynasiewicz.mutationtesting.controller

/**
 * How many runs each workspace has going. An adapter that mutates in place gets one run per
 * workspace whatever `concurrency.parallelRuns` says, since two runs would rewrite the same files.
 */
class RunSlots {
    fun interface Slot {
        fun release()
    }

    private val running = mutableMapOf<String, Int>()

    /** Whether [workspace] has a run going. */
    @Synchronized
    fun isRunning(workspace: String): Boolean = (running[workspace] ?: 0) > 0

    /** A slot, or null when the workspace is already at its limit. */
    @Synchronized
    fun acquire(workspace: String, mutatesInPlace: Boolean, parallelRuns: Int): Slot? {
        val limit = if (mutatesInPlace) 1 else parallelRuns
        val count = running[workspace] ?: 0
        if (count >= limit) return null
        running[workspace] = count + 1
        var released = false
        return Slot {
            synchronized(this) {
                if (released) return@synchronized
                released = true
                running[workspace] = running.getValue(workspace) - 1
            }
        }
    }
}
