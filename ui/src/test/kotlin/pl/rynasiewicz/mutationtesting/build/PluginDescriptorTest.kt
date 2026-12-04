package pl.rynasiewicz.mutationtesting.build

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import javax.xml.parsers.DocumentBuilderFactory

class PluginDescriptorTest {
    private val descriptor = run {
        val stream = javaClass.classLoader.getResourceAsStream("META-INF/plugin.xml")
        assertNotNull(stream, "META-INF/plugin.xml on the classpath")
        stream!!.use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).documentElement }
    }

    private fun texts(tag: String): List<String> {
        val nodes = descriptor.getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it).textContent.trim() }
    }

    @Test
    fun `plugin id is the Marketplace id from tech-stack`() {
        assertEquals(listOf("pl.rynasiewicz.mutationtestrunner"), texts("id"))
    }

    @Test
    fun `depends on the platform and the JSON module, both required`() {
        val depends = descriptor.getElementsByTagName("depends")
        val required = (0 until depends.length)
            .map { depends.item(it) as org.w3c.dom.Element }
            .filter { it.getAttribute("optional") != "true" }
            .map { it.textContent.trim() }
            .toSet()
        assertEquals(setOf("com.intellij.modules.platform", "com.intellij.modules.json"), required)
    }

    private fun attributes(tag: String, name: String): List<String> {
        val nodes = descriptor.getElementsByTagName(tag)
        return (0 until nodes.length).map { (nodes.item(it) as org.w3c.dom.Element).getAttribute(name) }
    }

    @Test
    fun `the Explorer is the only tool window and no action updates the plugin`() {
        assertEquals(listOf("Mutation Explorer"), attributes("toolWindow", "id"))
        assertEquals(emptyList<String>(), (attributes("action", "class") + attributes("action", "id")).filter { "PluginUpdater" in it || ".update." in it })
    }

    @Test
    fun `identity is Mutation Horde by rynasiewicz with a public vendor contact`() {
        assertEquals(listOf("Mutation Horde"), texts("name"))
        val vendor = descriptor.getElementsByTagName("vendor").item(0) as org.w3c.dom.Element
        assertEquals("rynasiewicz", vendor.textContent.trim())
        assertTrue(vendor.getAttribute("url").startsWith("https://"), "vendor url")
        val email = vendor.getAttribute("email")
        assertTrue(email.contains("@"), "vendor email")
        assertFalse(email.endsWith("work.example"), "vendor email must not be a work domain")
    }
}
