package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.MutationTerms

class ConfigLabelsTest {
    private val schema = ConfigJson.read(ConfigSchema.schemaText())

    private fun resolve(node: JsonNode): JsonNode = node["\$ref"]?.let { schema.at(it.asText().removePrefix("#")) } ?: node

    /** Every pointer pattern the overview can show: an array of scalars is one leaf, a map is one wildcard segment. */
    private fun leaves(node: JsonNode, pointer: String, out: MutableSet<String>, depth: Int = 0) {
        if (depth > 8) return
        val n = resolve(node)
        val properties = n["properties"]
        when {
            properties != null -> properties.properties().forEach { (k, v) -> leaves(v, "$pointer/$k", out, depth + 1) }
            n["type"]?.asText() == "array" -> {
                val items = resolve(n["items"])
                if (items["properties"] != null) {
                    leaves(items, "$pointer/*", out, depth + 1)
                } else {
                    out += pointer
                    items["oneOf"]?.map(::resolve)?.filter { it["properties"] != null }?.forEach { leaves(it, "$pointer/*", out, depth + 1) }
                }
            }
            n["type"]?.asText() == "object" -> out += "$pointer/*"
            else -> out += pointer
        }
    }

    private val schemaLeaves: Set<String> by lazy { sortedSetOf<String>().also { leaves(schema, "", it) } }

    private fun concrete(pattern: String) = pattern.replace("*", "0")

    @Test
    fun `every schema leaf has a complete entry`() {
        assertTrue(schemaLeaves.size > 40, "the walk found the leaves: $schemaLeaves")
        val missing = schemaLeaves.filter { ConfigLabels.forPointer(concrete(it)) == null }
        assertEquals(emptyList<String>(), missing)
        ConfigLabels.entries.forEach {
            assertTrue(it.label.isNotBlank() && it.help.isNotBlank(), it.pattern)
            assertTrue(it.order >= 0, it.pattern)
        }
    }

    @Test
    fun `no entry is dead and no leaf matches two entries`() {
        val dead = ConfigLabels.entries.filter { e -> schemaLeaves.none { e.matches(concrete(it)) } }.map { it.pattern }
        assertEquals(emptyList<String>(), dead)
        val ambiguous = schemaLeaves.filter { leaf -> ConfigLabels.entries.count { it.matches(concrete(leaf)) } > 1 }
        assertEquals(emptyList<String>(), ambiguous)
    }

    @Test
    fun `entry orders are unique`() {
        assertEquals(ConfigLabels.entries.size, ConfigLabels.entries.map { it.order }.toSet().size)
    }

    @Test
    fun `baselineRuns is labelled as unmutated test runs and states the per-adapter default`() {
        val entry = ConfigLabels.forPointer("/workspaces/0/baselineRuns")!!
        assertEquals("Unmutated test runs", entry.label)
        assertTrue("dart_mutant 2, PIT and Stryker.NET 1" in entry.help, entry.help)
    }

    @Test
    fun `timeout has the unit seconds`() {
        assertEquals("seconds", ConfigLabels.forPointer("/workspaces/0/defaults/timeout")!!.unit)
    }

    @Test
    fun `labels are sentence case and end with no colon`() {
        ConfigLabels.entries.forEach { e ->
            assertTrue(e.label.first().isUpperCase(), e.label)
            assertTrue(!e.label.endsWith(":"), e.label)
            val lateCapitals = e.label.split(' ', '-').drop(1).filter { w -> w.first().isUpperCase() && w.any { it.isLowerCase() } }
            assertEquals(emptyList<String>(), lateCapitals, e.label)
        }
    }

    @Test
    fun `a wildcard pattern matches any workspace index`() {
        assertEquals("Mutant sample", ConfigLabels.forPointer("/workspaces/0/defaults/sample")!!.label)
        assertEquals("Mutant sample", ConfigLabels.forPointer("/workspaces/3/defaults/sample")!!.label)
        assertNotNull(ConfigLabels.forPointer("/workspaces/12/adapter/windows/run"))
    }

    @Test
    fun `an unknown pointer returns null and does not throw`() {
        assertNull(ConfigLabels.forPointer("/workspaces/0/nothing/here"))
        assertNull(ConfigLabels.forPointer(""))
        assertNull(ConfigLabels.forPointer("/workspaces"))
    }

    @Test
    fun `a term that exists in MutationTerms is reused`() {
        assertSame(MutationTerms.PER_MUTANT_TIMEOUT, ConfigLabels.forPointer("/workspaces/0/defaults/timeout")!!.label)
        assertSame(MutationTerms.PARALLEL_JOBS, ConfigLabels.forPointer("/workspaces/0/defaults/jobs")!!.label)
    }
}
