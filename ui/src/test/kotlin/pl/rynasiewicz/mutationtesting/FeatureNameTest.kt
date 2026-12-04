package pl.rynasiewicz.mutationtesting

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.ConfigOverviewConfigurable
import pl.rynasiewicz.mutationtesting.config.ConfigSchemaProviderFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.extension
import kotlin.io.path.readText

class FeatureNameTest {
    private val main = Path.of("src/main")
    private val pluginXml = main.resolve("resources/META-INF/plugin.xml").readText()

    @Test
    fun `the Settings page is named Mutation Settings and the tool window Mutation Explorer`() {
        assertEquals("Mutation Settings", ConfigOverviewConfigurable(load = { error("unused") }).displayName)
        assertEquals("Mutation Settings", MutationTerms.SETTINGS_NAME)
        assertEquals("Mutation Explorer", MutationTerms.FEATURE_NAME)
    }

    private val unusedProject: com.intellij.openapi.project.Project = java.lang.reflect.Proxy.newProxyInstance(
        javaClass.classLoader,
        arrayOf(com.intellij.openapi.project.Project::class.java),
    ) { _, _, _ -> null } as com.intellij.openapi.project.Project

    @Test
    fun `no string resource names anything but the tool window Mutation Explorer`() {
        val props = Files.walk(main.resolve("resources")).use { it.toList() }.filter { it.extension == "properties" }
        val offenders = props.flatMap { f -> f.readText().lines().filter { MutationTerms.FEATURE_NAME in it }.map { "$f: $it" } }
        assertEquals(emptyList<String>(), offenders)
        assertEquals("Mutation Horde", Properties().also { p -> main.resolve("resources/messages/MutationBundle.properties").toFile().reader().use(p::load) }.getProperty("notification.group.name"))
        assertTrue(Regex("""<toolWindow id="Mutation Explorer"""").containsMatchIn(pluginXml))
    }

    @Test
    fun `the schema provider is named Mutation Explorer`() {
        val provider = ConfigSchemaProviderFactory().getProviders(unusedProject).single()
        assertEquals("Mutation Explorer", provider.name)
    }

    @Test
    fun `plugin xml configurable displayName is Mutation Settings and its id is unchanged`() {
        assertTrue(Regex("""<projectConfigurable[^>]*displayName="Mutation Settings"""", RegexOption.DOT_MATCHES_ALL).containsMatchIn(pluginXml))
        assertTrue(pluginXml.contains("""id="pl.rynasiewicz.mutationtestrunner.config""""))
        assertEquals("pl.rynasiewicz.mutationtestrunner.config", ConfigOverviewConfigurable(load = { error("unused") }).id)
    }

    @Test
    fun `no source file hard-codes the plugin id`() {
        val offenders = listOf(main, Path.of("../core/src/main")).flatMap { root -> Files.walk(root.resolve("kotlin")).use { it.toList() } }
            .filter { it.extension == "kt" && it.readText().contains("pl.rynasiewicz.mutationtestrunner\"") }
        assertEquals(emptyList<Path>(), offenders)
    }

    @Test
    fun `the tool window id stays and no string calls it Mutation Settings`() {
        assertTrue(pluginXml.contains("""<toolWindow id="Mutation Explorer""""))
        val offenders = listOf(main, Path.of("../core/src/main")).flatMap { root -> Files.walk(root).use { it.toList() } }
            .filter { Files.isRegularFile(it) && it.extension in setOf("kt", "properties") && it.fileName.toString() != "MutationTerms.kt" }
            .filter { it.readText().contains("Mutation Settings") }
        assertEquals(emptyList<Path>(), offenders)
    }

    @Test
    fun `the notification group id stays Mutation Test Runner`() {
        assertEquals("Mutation Test Runner", MutationTerms.NOTIFICATION_GROUP_ID)
        assertTrue(pluginXml.contains("""<notificationGroup id="Mutation Test Runner""""))
    }

    @Test
    fun `the notification group has a bundle key that resolves to Mutation Horde`() {
        assertTrue(pluginXml.contains("""bundle="messages.MutationBundle""""))
        assertTrue(pluginXml.contains("""key="notification.group.name""""))
        val props = Properties().apply { Files.newBufferedReader(main.resolve("resources/messages/MutationBundle.properties")).use(::load) }
        assertEquals("Mutation Horde", props.getProperty("notification.group.name"))
    }

    @Test
    fun `no user-visible string says Mutation Test Runner except the id constant`() {
        val offenders = listOf(main, Path.of("../core/src/main")).flatMap { root -> Files.walk(root).use { it.toList() } }.let { files ->
            files.filter { Files.isRegularFile(it) && it.extension in setOf("kt", "xml", "json", "properties") }
                .filter { path ->
                    path.readText().lines().any { line ->
                        line.contains("Mutation Test Runner") &&
                            !line.contains("NOTIFICATION_GROUP_ID =") &&
                            !line.contains("<notificationGroup id=")
                    }
                }.toList()
        }
        assertEquals(emptyList<Path>(), offenders)
    }

    @Test
    fun `notification group ids come from the shared constant`() {
        val offenders = listOf(main, Path.of("../core/src/main")).flatMap { root -> Files.walk(root.resolve("kotlin")).use { it.toList() } }.let { files ->
            files.filter { it.extension == "kt" }
                .filter { it.readText().contains("\"Mutation Test Runner\"") && it.fileName.toString() != "MutationTerms.kt" }
                .toList()
        }
        assertFalse(offenders.isNotEmpty(), "hardcoded group id in $offenders")
    }
}
