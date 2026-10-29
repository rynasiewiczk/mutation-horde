package pl.rynasiewicz.mutationtesting.runconfig

import com.intellij.execution.PsiLocation
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.RunConfigurationProducer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import java.nio.file.Files
import java.nio.file.Path

class MutationRunConfigurationProducerPlatformTest : BasePlatformTestCase() {
    private lateinit var root: Path
    private lateinit var producer: MutationRunConfigurationProducer

    override fun setUp() {
        super.setUp()
        root = Files.createTempDirectory("mutation-producer").toRealPath()
        Files.writeString(
            root.resolve(ConfigFiles.COMMITTED),
            """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"app","root":".",
               "sources":{"include":["lib/**/*.dart"]},"tests":{"include":["test/**/*_test.dart"],"preset":"dart"},
               "adapter":{"run":["x"],"capabilities":["fileTarget"]}}]}""",
        )
        listOf("lib/a.dart", "test/a_test.dart", "docs/readme.md").forEach {
            Files.createDirectories(root.resolve(it).parent)
            Files.writeString(root.resolve(it), "x")
        }
        producer = MutationRunConfigurationProducer({ root }, { true })
    }

    override fun tearDown() {
        try {
            root.toFile().deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    private fun context(rel: String): ConfigurationContext {
        val vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root.resolve(rel))!!
        val psi: PsiElement = if (vf.isDirectory) PsiManager.getInstance(project).findDirectory(vf)!! else PsiManager.getInstance(project).findFile(vf)!!
        return ConfigurationContext.createEmptyContextForLocation(PsiLocation(psi))
    }

    fun `test the producer is registered`() {
        assertNotNull(RunConfigurationProducer.getInstance(MutationRunConfigurationProducer::class.java))
    }

    fun `test a source file produces a configuration targeting it`() {
        val configuration = producer.createConfigurationFromContext(context("lib/a.dart"))!!.configuration as MutationRunConfiguration
        assertEquals(RunSettings(workspace = "app", target = "lib/a.dart"), configuration.settings)
    }

    fun `test a test file targets its related source`() {
        val configuration = producer.createConfigurationFromContext(context("test/a_test.dart"))!!.configuration as MutationRunConfiguration
        assertEquals("lib/a.dart", configuration.settings.target)
    }

    fun `test a file outside every glob produces nothing`() {
        assertNull(producer.createConfigurationFromContext(context("docs/readme.md")))
    }

    fun `test an untrusted project produces nothing`() {
        assertNull(MutationRunConfigurationProducer({ root }, { false }).createConfigurationFromContext(context("lib/a.dart")))
    }

    fun `test an existing configuration with the same workspace and target is reused`() {
        val configuration = producer.createConfigurationFromContext(context("lib/a.dart"))!!.configuration as MutationRunConfiguration
        assertTrue(producer.isConfigurationFromContext(configuration, context("lib/a.dart")))
        assertFalse(producer.isConfigurationFromContext(configuration, context("test/a_test.dart").also { configuration.settings = configuration.settings.copy(target = "lib/b.dart") }))
    }
}
