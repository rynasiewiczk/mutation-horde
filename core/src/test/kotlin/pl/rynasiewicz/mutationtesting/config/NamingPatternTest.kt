package pl.rynasiewicz.mutationtesting.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class NamingPatternTest {
    @Test
    fun `dir, name and ext bind from a path`() {
        val pattern = NamingPattern.parse("{dir}/{name}_test.{ext}")
        assertEquals(mapOf("dir" to "a/b", "name" to "foo", "ext" to "dart"), pattern.match("a/b/foo_test.dart"))
    }

    @Test
    fun `an empty dir swallows its separator`() {
        assertEquals(mapOf("dir" to "", "name" to "foo", "ext" to "dart"), NamingPattern.parse("{dir}/{name}_test.{ext}").match("foo_test.dart"))
    }

    @Test
    fun `ext is the last extension, so a name may hold dots`() {
        assertEquals(mapOf("name" to "foo.g", "ext" to "dart"), NamingPattern.parse("{name}.{ext}").match("foo.g.dart"))
    }

    @Test
    fun `a subject not of the pattern's shape does not match`() {
        assertNull(NamingPattern.parse("{name}_test.{ext}").match("foo.dart"))
    }

    @Test
    fun `an unknown placeholder is an error naming it`() {
        val error = assertThrows<NamingException> { NamingPattern.parse("{base}_test.{ext}") }
        assertTrue(error.message!!.contains("{base}"), error.message)
    }

    @Test
    fun `string and object entries read and write back unchanged`() {
        val tree = ConfigJson.read("""["{name}_test.{ext}", {"source": "{dir}/{name}.{ext}", "test": "{dir}/{name}_test.{ext}"}]""")
        val entries = tree.map { ConfigJson.mapper.treeToValue(it, NamingEntry::class.java) }
        assertEquals(listOf(NamingEntry(test = "{name}_test.{ext}"), NamingEntry("{dir}/{name}.{ext}", "{dir}/{name}_test.{ext}")), entries)
        assertEquals(tree, ConfigJson.mapper.valueToTree(entries))
    }
}
