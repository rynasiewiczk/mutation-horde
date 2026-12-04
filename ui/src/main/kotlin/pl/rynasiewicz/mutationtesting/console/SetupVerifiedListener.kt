package pl.rynasiewicz.mutationtesting.console

import com.intellij.util.messages.Topic

/**
 * Told when the setup wizard's background verification ends (the adapter built, `describe` and target listing
 * tried), so views of the project reload: an adapter that is built only then lists no targets before it.
 * Published from a background thread: a subscriber must switch to the EDT before it touches Swing.
 */
fun interface SetupVerifiedListener {
    fun setupVerified()

    companion object {
        @Topic.ProjectLevel
        val TOPIC = Topic.create("Mutation setup verified", SetupVerifiedListener::class.java)
    }
}
