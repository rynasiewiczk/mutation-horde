package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros

/**
 * Which Explorer tree nodes are expanded, kept across refreshes and IDE sessions (workspace file).
 * A node is keyed by its workspace plus its target path, so it survives the tree being rebuilt.
 * Until the user folds anything ([initialized] false), the tree's default — roots expanded — applies.
 */
@Service(Service.Level.PROJECT)
@State(name = "MutationExplorerFolding", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class ExplorerFolding : PersistentStateComponent<ExplorerFolding.Data> {
    class Data {
        var initialized: Boolean = false
        var expanded: MutableSet<String> = linkedSetOf()
    }

    private var data = Data()

    override fun getState(): Data = data
    override fun loadState(state: Data) { data = state }

    val initialized: Boolean get() = data.initialized

    fun isExpanded(key: String): Boolean = key in data.expanded

    fun set(key: String, expanded: Boolean) {
        data.initialized = true
        if (expanded) data.expanded.add(key) else data.expanded.remove(key)
    }

    companion object {
        fun rootKey(workspace: String) = workspace
        fun nodeKey(workspace: String, path: String) = "$workspace\u0000$path"
    }
}
