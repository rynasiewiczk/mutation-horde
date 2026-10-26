package pl.rynasiewicz.mutationtesting.settings

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project

@Service(Service.Level.APP)
@State(name = "DartMutationTestingAppSettings", storages = [Storage("dartMutationTesting.xml")])
class MutationAppSettings : PersistentStateComponent<AppSettingsState> {
    private var state = AppSettingsState()

    override fun getState() = state

    override fun loadState(state: AppSettingsState) {
        this.state = state
    }

    companion object {
        fun getInstance(): MutationAppSettings = service()
    }
}

@Service(Service.Level.PROJECT)
@State(name = "DartMutationTestingProjectSettings", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class MutationProjectSettings(private val project: Project) : PersistentStateComponent<ProjectSettingsState> {
    private var state = ProjectSettingsState()

    override fun getState() = state

    override fun loadState(state: ProjectSettingsState) {
        this.state = state
    }

    fun resolvedPaths(): ResolvedPaths = state.resolve(project.basePath ?: "")

    companion object {
        fun getInstance(project: Project): MutationProjectSettings = project.service()
    }
}
