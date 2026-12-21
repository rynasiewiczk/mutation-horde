package pl.rynasiewicz.mutationtesting.console

import com.intellij.util.messages.Topic

/**
 * A run ended with, or cleared, an adapter setup problem: the Explorer re-reads the standing problems from the
 * describe cache. Published from a background thread: a subscriber must switch to the EDT before it touches Swing.
 */
fun interface SetupProblemListener {
    fun setupProblemsChanged()

    companion object {
        @Topic.ProjectLevel
        val TOPIC = Topic.create("Mutation setup problems changed", SetupProblemListener::class.java)
    }
}
