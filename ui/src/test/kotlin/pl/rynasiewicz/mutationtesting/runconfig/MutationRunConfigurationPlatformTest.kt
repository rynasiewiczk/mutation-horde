package pl.rynasiewicz.mutationtesting.runconfig

import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import org.jdom.Element

class MutationRunConfigurationPlatformTest : BasePlatformTestCase() {
    private fun newConfiguration(): MutationRunConfiguration {
        val type = ConfigurationTypeUtil.findConfigurationType(MutationRunConfigurationType::class.java)
        return type.configurationFactories.single().createTemplateConfiguration(project) as MutationRunConfiguration
    }

    fun `test the configuration type is registered`() {
        assertNotNull(ConfigurationTypeUtil.findConfigurationType(MutationRunConfigurationType.ID))
    }

    fun `test write then read gives equal settings`() {
        val written = newConfiguration().apply {
            settings = RunSettings(workspace = "app", target = "lib/a", tests = "t", sample = 5, nested = false, timeout = 30, jobs = 2)
        }
        val element = Element("configuration")
        written.writeExternal(element)
        val read = newConfiguration().apply { readExternal(element) }
        assertEquals(written.settings, read.settings)
    }

    fun `test an absent field is not written`() {
        val element = Element("configuration")
        newConfiguration().apply { settings = RunSettings(workspace = "app") }.writeExternal(element)
        val read = newConfiguration().apply { readExternal(element) }
        assertEquals(RunSettings(workspace = "app"), read.settings)
        assertNull(element.getAttribute("mutation-sample"))
    }

    fun `test the editor round-trips settings`() {
        val settings = RunSettings(workspace = "app", target = "lib/a", sample = 5, nested = true, jobs = 2)
        val source = newConfiguration().apply { this.settings = settings }
        val target = newConfiguration()
        val editor = MutationRunEditor(project)
        try {
            editor.component
            editor.resetFrom(source)
            editor.applyTo(target)
        } finally {
            com.intellij.openapi.util.Disposer.dispose(editor)
        }
        assertEquals(settings, target.settings)
    }
}
