package pl.rynasiewicz.mutationtesting.settings

import com.intellij.util.messages.Topic

fun interface MutationSettingsListener {
    fun settingsChanged()

    companion object {
        @Topic.ProjectLevel
        val TOPIC = Topic.create("Dart mutation testing settings", MutationSettingsListener::class.java)
    }
}
