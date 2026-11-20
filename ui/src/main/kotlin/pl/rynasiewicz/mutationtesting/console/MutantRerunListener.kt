package pl.rynasiewicz.mutationtesting.console

import com.intellij.util.messages.Topic
import pl.rynasiewicz.mutationtesting.controller.MutantStatus

/** Told when a single-mutant rerun finishes, with the status it gave that mutant; the run itself is stored as a subset. */
fun interface MutantRerunListener {
    fun rerun(workspace: String, mutantId: String, status: MutantStatus)

    companion object {
        @Topic.ProjectLevel
        val TOPIC = Topic.create("Mutant rerun finished", MutantRerunListener::class.java)
    }
}
