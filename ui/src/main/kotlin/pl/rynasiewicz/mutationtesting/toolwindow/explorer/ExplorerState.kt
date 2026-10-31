package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import pl.rynasiewicz.mutationtesting.console.RunStoredListener

/** The Explorer's current roots, reloaded through [load] on demand and whenever a run is stored. */
class ExplorerState(private val load: () -> List<ExplorerRoot>) {
    @Volatile
    var roots: List<ExplorerRoot> = emptyList()
        private set

    private val listeners = mutableListOf<(List<ExplorerRoot>) -> Unit>()

    fun onChange(listener: (List<ExplorerRoot>) -> Unit) {
        listeners += listener
    }

    fun refresh() {
        roots = load()
        listeners.forEach { it(roots) }
    }

    fun connect(project: Project, parent: Disposable) {
        project.messageBus.connect(parent).subscribe(RunStoredListener.TOPIC, RunStoredListener { refresh() })
    }
}
