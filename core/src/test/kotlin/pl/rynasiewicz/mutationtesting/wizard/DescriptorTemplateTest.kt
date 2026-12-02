package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import pl.rynasiewicz.mutationtesting.config.Os
import java.nio.file.Path

class DescriptorTemplateTest {
    private val descriptor = AdapterDescriptors.bundled().first { it.id == "dart_mutant" }
    private val root = Path.of("ws")
    private val template = DescriptorTemplate(descriptor, root, mapOf("package" to "mine"))
    private val adapterDir = root.resolve(DescriptorWorkspace.adapterDir(descriptor.adapter)).toString()
    private val adapterRef = DescriptorWorkspace.adapterDirReference(descriptor.adapter)

    @Test
    fun `a known variable expands for a prerequisite argv and stays a run-time reference for the config`() {
        assertEquals("$root/x", template.text("\${workspaceRoot}/x"))
        assertEquals("$adapterDir/x", template.text("\${adapterDir}/x"))
        assertEquals("\${workspaceRoot}/x", template.text("\${workspaceRoot}/x", keepEscapes = true))
        assertEquals("$adapterRef/x", template.text("\${adapterDir}/x", keepEscapes = true))
    }

    @Test
    fun `an answer expands only in the config, and a missing one throws there`() {
        assertEquals("mine", template.text("\${answer:package}", keepEscapes = true))
        assertThrows<IllegalArgumentException> { template.text("\${answer:other}", keepEscapes = true) }
        assertEquals("\${answer:package}", template.text("\${answer:package}"))
    }

    @Test
    fun `an unknown reference is left as written and listed by unknownVariables`() {
        assertEquals("\${nope}", template.text("\${nope}"))
        assertEquals("\${nope}", template.text("\${nope}", keepEscapes = true))
        val tree = ObjectMapper().readTree("""{"a": ["${'$'}{nope}", "${'$'}{workspaceRoot}", "${'$'}{answer:package}", "${'$'}${'$'}{x}"]}""")
        val errors = DescriptorTemplate.unknownVariables(tree, "/w", setOf("package"))
        assertEquals(listOf("/w/a/0"), errors.map { it.pointer })
        assertTrue("\${nope}" in errors.single().message, errors.toString())
    }

    @Test
    fun `the escape stays for the runtime config and is a literal in a prerequisite argv`() {
        assertEquals("\$\${x}", template.text("\$\${x}", keepEscapes = true))
        assertEquals("\${x}", template.text("\$\${x}"))
        assertEquals("a \${x} $root", template.text("a \$\${x} \${workspaceRoot}"))
        assertEquals("\$\${x}", template.text("\$\$\${x}"))
        assertEquals("\$\$\${x}", template.text("\$\$\${x}", keepEscapes = true))
    }

    @Test
    fun `the executable swap happens on Windows only`() {
        val command = listOf("tool", "--a", "\${workspaceRoot}")
        assertEquals(listOf("tool.bat", "--a", "$root"), template.argv(command, "tool.bat", Os.WINDOWS))
        assertEquals(listOf("tool", "--a", "$root"), template.argv(command, "tool.bat", Os.LINUX))
        assertEquals(listOf("tool", "--a", "$root"), template.argv(command, null, Os.WINDOWS))
        assertEquals(emptyList<String>(), template.argv(emptyList(), "tool.bat", Os.WINDOWS))
    }
}
