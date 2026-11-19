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

    fun `test the editor shows the catalogue labels`() {
        val editor = MutationRunEditor(project)
        try {
            val texts = labelTexts(editor.component)
            assertTrue(texts.toString(), "Include subfolders:" in texts)
            assertTrue(texts.toString(), "Mutant sample:" in texts)
            assertTrue(texts.toString(), RunEditorLabels.TIMEOUT in texts)
            assertTrue(texts.toString(), RunEditorComments.TIMEOUT in texts)
        } finally {
            com.intellij.openapi.util.Disposer.dispose(editor)
        }
    }

    fun `test the jobs field is hidden without parallelJobs and kept while it holds a value`() {
        val editor = MutationRunEditor(project)
        try {
            editor.component
            editor.resetFrom(newConfiguration().apply { settings = RunSettings(workspace = "app") })
            assertFalse(editor.jobs.isVisible)
            editor.resetFrom(newConfiguration().apply { settings = RunSettings(workspace = "app", jobs = 2) })
            assertTrue(editor.jobs.isVisible)
        } finally {
            com.intellij.openapi.util.Disposer.dispose(editor)
        }
    }

    fun `test the editor uses an ellipsis and the in-place notice has no semicolon`() {
        val editor = MutationRunEditor(project)
        try {
            editor.component
            editor.resetFrom(newConfiguration().apply { settings = RunSettings(workspace = "app") })
            val texts = labelTexts(editor.component)
            assertTrue(texts.toString(), texts.none { it.contains("...") })
            assertTrue(texts.toString(), texts.none { it.contains("rewrites source files") && it.contains(";") })
        } finally {
            com.intellij.openapi.util.Disposer.dispose(editor)
        }
    }

    private fun labelTexts(component: java.awt.Component): List<String> = buildList {
        if (component is javax.swing.JLabel) add(component.text)
        if (component is java.awt.Container) component.components.forEach { addAll(labelTexts(it)) }
    }

    fun `test applying the editor keeps the settings it does not show and shows the base read-only`() {
        val settings = RunSettings(workspace = "app", target = "lib/a", subset = true, testsRestricted = true, audit = true, since = "origin/main", mutants = "m1")
        val configuration = newConfiguration().apply { this.settings = settings }
        val editor = MutationRunEditor(project)
        try {
            editor.component
            editor.resetFrom(configuration)
            editor.applyTo(configuration)
            val texts = labelTexts(editor.component)
            assertTrue(texts.toString(), texts.any { "origin/main" in it })
        } finally {
            com.intellij.openapi.util.Disposer.dispose(editor)
        }
        assertEquals(settings, configuration.settings)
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
