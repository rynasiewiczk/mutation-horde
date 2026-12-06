package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.wizard.AdapterDescriptors
import pl.rynasiewicz.mutationtesting.wizard.DescriptorLoad
import java.nio.file.Files
import java.nio.file.Path

class MarkerDescriptionTest {
    @TempDir
    lateinit var root: Path

    private val fifth = MarkerDescription(
        commentPrefix = "# lint-ignore",
        reasonSeparator = " -- ",
        filterSource = MarkerFilterSource.ADAPTER,
        filterRequired = true,
        forbiddenChars = "-,;",
        whitespace = MarkerWhitespace.NONE,
    )

    @Test
    fun `each dialect name maps to its built-in description`() {
        val expected = mapOf(
            IgnoreMarkerDialect.MUTATION_IGNORE to Triple("// mutation-ignore next-line", " : ", MarkerFilterSource.DIFF),
            IgnoreMarkerDialect.PIT to Triple("// mutation-ignore next-line", " : ", MarkerFilterSource.MUTATOR_ID),
            IgnoreMarkerDialect.STRYKER to Triple("// Stryker disable once", " : ", MarkerFilterSource.ADAPTER),
            IgnoreMarkerDialect.STRYKER_JS to Triple("// Stryker disable next-line", ": ", MarkerFilterSource.MUTATOR_ID),
        )
        for (dialect in IgnoreMarkerDialect.entries) {
            val d = MarkerDescription.of(dialect)
            assertEquals(expected.getValue(dialect), Triple(d.commentPrefix, d.reasonSeparator, d.filterSource), "$dialect")
            assertEquals(emptyList<String>(), d.problems(), "$dialect")
        }
        assertTrue(MarkerDescription.of(IgnoreMarkerDialect.STRYKER).filterRequired)
        assertTrue(!MarkerDescription.of(IgnoreMarkerDialect.PIT).filterRequired)
    }

    private fun config(adapterExtra: String) =
        """{"configVersion":2,"protocolVersion":1,"workspaces":[{"name":"app","root":".","adapter":{"run":["x"]$adapterExtra}}]}"""

    private fun load(adapterExtra: String): LoadResult {
        Files.writeString(root.resolve(ConfigFiles.COMMITTED), config(adapterExtra))
        return ConfigLoader.load(root, emptyList())
    }

    private val inline = """"ignoreMarker":{"commentPrefix":"# lint-ignore","reasonSeparator":" -- ","filterSource":"adapter","filterRequired":true,"forbiddenChars":"-,;","whitespace":"none"}"""

    @Test
    fun `an inline description is parsed`() {
        val result = load(",$inline")
        assertEquals(emptyList<LocatedError>(), result.errors)
        assertEquals(fifth, result.config!!.workspaces!!.single().adapter!!.markerDescription())
    }

    @Test
    fun `setting both the description and the short-hand is an error at the description`() {
        val result = load(""",$inline,"ignoreMarkerDialect":"pit"""")
        assertEquals(listOf("/workspaces/0/adapter/ignoreMarker"), result.errors.map { it.pointer }.distinct())
        assertTrue(result.errors.single().message.contains("not both"))
    }

    @Test
    fun `a description in a version 1 config is an error, as an older plugin would refuse it`() {
        Files.writeString(root.resolve(ConfigFiles.COMMITTED), config(",$inline").replace("\"configVersion\":2", "\"configVersion\":1"))
        val result = ConfigLoader.load(root, emptyList())
        assertEquals(listOf("/workspaces/0/adapter/ignoreMarker"), result.errors.map { it.pointer })
        assertTrue(result.errors.single().message.contains("configVersion 2"))
    }

    @Test
    fun `a diff description must forbid the arrow and the placeholder`() {
        val diff = MarkerDescription.of(IgnoreMarkerDialect.MUTATION_IGNORE)
        assertEquals(emptyList<String>(), diff.problems())
        assertTrue(diff.copy(forbiddenChars = ",:\n\r*?").problems().any { "→" in it })
        assertTrue(diff.copy(forbiddenChars = ",:\n\r→?").problems().any { "'*'" in it })
    }

    @Test
    fun `without a description the short-hand, or mutation-ignore, gives it`() {
        assertEquals(MarkerDescription.of(IgnoreMarkerDialect.STRYKER), load(""","ignoreMarkerDialect":"stryker"""").config!!.workspaces!!.single().adapter!!.markerDescription())
        assertEquals(MarkerDescription.of(IgnoreMarkerDialect.MUTATION_IGNORE), load("").config!!.workspaces!!.single().adapter!!.markerDescription())
    }

    @Test
    fun `the strict schema rejects an unknown field of the description, with its path`() {
        val result = load(""","ignoreMarker":{"commentPrefix":"#","reasonSeparator":" : ","filterSource":"diff","colour":"red"}""")
        assertEquals(listOf("/workspaces/0/adapter/ignoreMarker"), result.errors.map { it.pointer }.distinct())
    }

    @Test
    fun `a malformed description is an error at its own path`() {
        val result = load(""","ignoreMarker":{"commentPrefix":"#","reasonSeparator":" : ","filterSource":"sideways"}""")
        assertEquals(listOf("/workspaces/0/adapter/ignoreMarker/filterSource"), result.errors.map { it.pointer }.distinct())
        val missing = load(""","ignoreMarker":{"commentPrefix":"#"}""")
        assertEquals(listOf("/workspaces/0/adapter/ignoreMarker"), missing.errors.map { it.pointer }.distinct())
    }

    @Test
    fun `a description that lets the filter carry the separator or a line break is rejected`() {
        val open = fifth.copy(forbiddenChars = ",;")
        assertTrue(open.problems().any { "-" in it }, open.problems().toString())
        val noBreak = MarkerDescription.of(IgnoreMarkerDialect.MUTATION_IGNORE).copy(forbiddenChars = ",:*?→")
        assertTrue(noBreak.problems().any { "line break" in it }, noBreak.problems().toString())
        val result = load(""","ignoreMarker":{"commentPrefix":"#","reasonSeparator":" : ","filterSource":"adapter","forbiddenChars":"","whitespace":"inner"}""")
        assertEquals(listOf("/workspaces/0/adapter/ignoreMarker"), result.errors.map { it.pointer }.distinct())
    }

    @Test
    fun `a multi-line prefix or separator is rejected`() {
        assertTrue(fifth.copy(commentPrefix = "a\nb").problems().isNotEmpty())
        assertTrue(fifth.copy(reasonSeparator = "").problems().isNotEmpty())
    }

    private fun descriptor(adapterExtra: String): ObjectNode {
        val text = AdapterDescriptors::class.java.getResource("/adapters/stryker-net.json")!!.readText()
        val tree = ConfigJson.read(text) as ObjectNode
        val adapter = tree["workspace"]["adapter"] as ObjectNode
        adapter.remove("ignoreMarkerDialect")
        if (adapterExtra.isNotEmpty()) adapter.set<ObjectNode>("ignoreMarker", ConfigJson.read(adapterExtra))
        return tree
    }

    @Test
    fun `a descriptor may carry an inline description and a malformed one is a descriptor error with its path`() {
        val ok = descriptor("""{"commentPrefix":"# x","reasonSeparator":" : ","filterSource":"adapter","forbiddenChars":":,","whitespace":"none"}""")
        assertTrue(AdapterDescriptors.parse(ok) is DescriptorLoad.Ok)
        val bad = descriptor("""{"commentPrefix":"# x","reasonSeparator":" : ","filterSource":"adapter","forbiddenChars":"","whitespace":"inner"}""")
        val invalid = AdapterDescriptors.parse(bad) as DescriptorLoad.Invalid
        assertEquals(listOf("/workspace/adapter/ignoreMarker"), invalid.errors.map { it.pointer }.distinct())
        val unknown = descriptor("""{"commentPrefix":"# x","reasonSeparator":" : ","filterSource":"adapter","nope":1}""")
        assertTrue(AdapterDescriptors.parse(unknown) is DescriptorLoad.Invalid)
    }

    @Test
    fun `the bundled descriptors still name their dialect and map to a valid description`() {
        for (d in AdapterDescriptors.bundled()) {
            val name = d.workspace["adapter"].path("ignoreMarkerDialect").takeUnless { it.isMissingNode }?.asText()
            if (name != null) {
                val dialect = IgnoreMarkerDialect.entries.single { ConfigJson.mapper.writeValueAsString(it) == "\"$name\"" }
                assertEquals(emptyList<String>(), MarkerDescription.of(dialect).problems(), d.id)
            }
        }
    }
}
