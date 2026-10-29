package pl.rynasiewicz.mutationtesting.runconfig

import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.LazyRunConfigurationProducer
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.GeneratedSourcesFilter
import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiElement
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.isTrustedForMutationRuns
import java.nio.file.Path

/** Right-click a file or directory in the Project view to mutate it; the matching rules are [ProducerMatch]'s. */
class MutationRunConfigurationProducer(
    private val projectRoot: (Project) -> Path,
    private val isTrusted: (Project) -> Boolean,
) : LazyRunConfigurationProducer<MutationRunConfiguration>() {

    constructor() : this({ Path.of(it.basePath!!) }, { it.isTrustedForMutationRuns() })

    override fun getConfigurationFactory(): ConfigurationFactory =
        ConfigurationTypeUtil.findConfigurationType(MutationRunConfigurationType::class.java).configurationFactories.single()

    private fun produce(context: ConfigurationContext): RunSettings? {
        val file = context.location?.virtualFile ?: return null
        if (!file.isInLocalFileSystem) return null
        val project = context.project
        val root = projectRoot(project)
        val match = ProducerMatch { workspace, workspaceRoot -> WorkspaceDiscovery.of(project.service<MutationRuns>().slots, workspace, workspaceRoot) }
        return match.match(
            ConfigLoader.load(root, emptyList()).config,
            isTrusted(project),
            root,
            file.toNioPath(),
            file.isDirectory,
            GeneratedSourcesFilter.isGeneratedSourceByAnyFilter(file, project),
        )
    }

    override fun setupConfigurationFromContext(configuration: MutationRunConfiguration, context: ConfigurationContext, sourceElement: Ref<PsiElement>): Boolean {
        val settings = produce(context) ?: return false
        configuration.settings = settings
        configuration.name = "Mutate ${settings.target ?: settings.workspace}"
        return true
    }

    override fun isConfigurationFromContext(configuration: MutationRunConfiguration, context: ConfigurationContext): Boolean {
        val settings = produce(context) ?: return false
        return ProducerMatch.sameAs(configuration.settings, settings)
    }
}
