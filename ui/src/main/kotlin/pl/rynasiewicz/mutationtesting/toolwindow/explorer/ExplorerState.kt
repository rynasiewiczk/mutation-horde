package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import pl.rynasiewicz.mutationtesting.console.RunStoredListener
import pl.rynasiewicz.mutationtesting.controller.HashCache
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

/** The Explorer's current roots, reloaded through [load] on demand, whenever a run is stored and after file changes. */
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

    /**
     * Feeds VFS events to [cache] (a content change drops only that file's hash, anything else drops the
     * listings) and asks [reload] once per burst of events.
     */
    fun connectFiles(project: Project, parent: Disposable, cache: HashCache, reload: (() -> Unit) -> Unit) {
        val pending = AtomicBoolean(false)
        project.messageBus.connect(parent).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                val content = events.filterIsInstance<VFileContentChangeEvent>()
                cache.invalidate(content.mapNotNull { runCatching { Path.of(it.path) }.getOrNull() })
                if (content.size != events.size) cache.structureChanged()
                if (events.isNotEmpty() && pending.compareAndSet(false, true)) reload { pending.set(false); refresh() }
            }
        })
    }
}

/** One [HashCache] per project, shared by every Explorer refresh. */
@Service(Service.Level.PROJECT)
class ProjectHashCache {
    val cache = HashCache()
}
