package pl.rynasiewicz.mutationtesting.console

import com.intellij.util.messages.Topic

/** Told when a run is stored in a workspace's history, so views of that history can reload. */
fun interface RunStoredListener {
    fun runStored(workspace: String)

    companion object {
        @Topic.ProjectLevel
        val TOPIC = Topic.create("Mutation run stored", RunStoredListener::class.java)
    }
}
