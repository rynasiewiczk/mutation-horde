package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class ConfigSchemaTest {
    private fun resource(name: String): JsonNode =
        ConfigJson.read(javaClass.getResource("/configs/$name")!!.readText())

    private val schemaTree: JsonNode = ConfigJson.read(javaClass.getResource(ConfigSchema.RESOURCE)!!.readText())

    private fun example(): ObjectNode = resource("spec-example.json") as ObjectNode
    private fun ObjectNode.workspace(): ObjectNode = (this["workspaces"] as ArrayNode)[0] as ObjectNode
    private fun ObjectNode.adapter(): ObjectNode = workspace()["adapter"] as ObjectNode

    private fun pointers(tree: JsonNode) = ConfigSchema.validate(tree).map { it.pointer }

    @Test
    fun `baselineRuns accepts a whole number from 1 and rejects zero, negatives and non-integers`() {
        fun errors(json: String) = ConfigSchema.validate(example().also { it.workspace().set<JsonNode>("baselineRuns", ConfigJson.read(json)) })
        assertEquals(emptyList<ConfigError>(), errors("1"))
        assertEquals(emptyList<ConfigError>(), errors("5"))
        listOf("0", "-1", "1.5", "\"2\"").forEach { assertTrue(errors(it).isNotEmpty(), it) }
    }

    @Test
    fun `minAdapterVersion takes a dotted numeric version only`() {
        listOf("1", "1.1", "1.10.0").forEach {
            assertEquals(emptyList<String>(), pointers(example().apply { adapter().put("minAdapterVersion", it) }), it)
        }
        listOf("v1.1", "1.1.0-rc1", "", "latest").forEach {
            assertEquals(listOf("/workspaces/0/adapter/minAdapterVersion"), pointers(example().apply { adapter().put("minAdapterVersion", it) }), it)
        }
        assertEquals(listOf("/workspaces/0/adapter/minAdapterVersion"), pointers(example().apply { adapter().put("minAdapterVersion", 1) }))
    }

    @Test
    fun `the baselineRuns and ignores capabilities are accepted`() {
        val tree = example().also { (it.adapter().putArray("capabilities")).add("baselineRuns").add("ignores") }
        assertEquals(emptyList<String>(), pointers(tree))
    }

    @Test
    fun `the config protocolVersion accepts 1 and 2 and rejects others`() {
        fun errors(v: Int) = ConfigSchema.validate(example().also { it.put("protocolVersion", v) }).map { it.pointer }
        assertEquals(emptyList<String>(), errors(1))
        assertEquals(emptyList<String>(), errors(2))
        assertEquals(listOf("/protocolVersion"), errors(3))
    }

    @Test
    fun `the baselineRuns description states the per-adapter default`() {
        val description = ConfigJson.read(ConfigSchema.schemaText()).at("/\$defs/workspace/properties/baselineRuns/description").asText()
        assertTrue("dart_mutant 2, PIT and Stryker.NET 1" in description, description)
    }

    @Test
    fun `a mutators selection validates and an unknown key in it does not`() {
        val ok = example().also { it.workspace().set<JsonNode>("mutators", ConfigJson.read("""{"include":["a*"],"exclude":["b"]}""")) }
        assertEquals(emptyList<ConfigError>(), ConfigSchema.validate(ok))
        val bad = example().also { it.workspace().set<JsonNode>("mutators", ConfigJson.read("""{"skip":["b"]}""")) }
        assertTrue(ConfigSchema.validate(bad).isNotEmpty())
    }

    @Test
    fun `the spec example validates`() {
        assertEquals(emptyList<ConfigError>(), ConfigSchema.validate(example()))
    }

    @Test
    fun `a file using every key validates`() {
        assertEquals(emptyList<ConfigError>(), ConfigSchema.validate(resource("every-key.json")))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "/properties/configVersion", "/properties/protocolVersion", "/properties/workspaces",
            "/\$defs/workspace/properties/sources/properties/include", "/\$defs/workspace/properties/sources/properties/exclude",
            "/\$defs/workspace/properties/tests/properties/include", "/\$defs/workspace/properties/tests/properties/naming",
            "/\$defs/workspace/properties/adapter/properties/prepare", "/\$defs/workspace/properties/adapter/properties/listTargets",
            "/\$defs/workspace/properties/adapter/properties/run", "/\$defs/workspace/properties/adapter/properties/cleanup",
            "/\$defs/workspace/properties/adapter/properties/describe", "/\$defs/workspace/properties/timeouts/properties/describe",
            "/\$defs/workspace/properties/adapter/properties/events", "/\$defs/workspace/properties/adapter/properties/eventPrefix",
            "/\$defs/workspace/properties/adapter/properties/reportRoot",
            "/\$defs/workspace/properties/adapter/properties/mutatesInPlace", "/\$defs/workspace/properties/adapter/properties/mutantRunMutatesInPlace",
            "/\$defs/workspace/properties/adapter/properties/exclusiveRun", "/\$defs/workspace/properties/adapter/properties/ignoreMarkerDialect", "/\$defs/workspace/properties/adapter/properties/ignoreMarker", "/\$defs/workspace/properties/adapter/properties/minAdapterVersion",
            "/\$defs/workspace/properties/adapter/properties/capabilities",
            "/\$defs/workspace/properties/results/properties/statusMap", "/\$defs/workspace/properties/results/properties/thresholds",
            "/\$defs/workspace/properties/storage/properties/keepRuns", "/\$defs/workspace/properties/storage/properties/keepDays",
            "/\$defs/workspace/properties/storage/properties/reportName", "/\$defs/workspace/properties/watch",
            "/\$defs/workspace/properties/prompts", "/\$defs/workspace/properties/concurrency/properties/parallelRuns",
            "/\$defs/workspace/properties/defaults/properties/jobs", "/\$defs/workspace/properties/defaults/properties/timeout",
            "/\$defs/workspace/properties/timeouts/properties/listTargets", "/\$defs/workspace/properties/timeouts/properties/run",
            "/\$defs/workspace/properties/tree/properties/grouping", "/\$defs/workspace/properties/tree/properties/defaultFilter",
            "/\$defs/workspace/properties/output/properties/noisePatterns",
            "/\$defs/osOverride", "/\$defs/osOverride/properties/executable", "/\$defs/workspace/properties/adapter/properties/windows",
            "/\$defs/workspace/properties/adapter/properties/unix",
        ],
    )
    fun `every configuration key is in the schema with a description`(pointer: String) {
        val node = schemaTree.at(pointer)
        assertTrue(!node.isMissingNode, "missing $pointer")
        val described = node.has("description") ||
            (node["\$ref"]?.asText()?.let { schemaTree.at(it.removePrefix("#")).has("description") } ?: false)
        assertTrue(described, "no description at $pointer")
    }

    @Test
    fun `the adapter's single-mutant and exclusive-run keys take booleans only`() {
        for (key in listOf("mutantRunMutatesInPlace", "exclusiveRun")) {
            assertEquals(emptyList<String>(), pointers(example().apply { adapter().put(key, true) }), key)
            assertEquals(listOf("/workspaces/0/adapter/$key"), pointers(example().apply { adapter().put(key, "yes") }), key)
        }
    }

    @Test
    fun `ignoreMarkerDialect takes only mutation-ignore, pit, stryker or stryker-js, and absent means mutation-ignore`() {
        for (dialect in listOf("mutation-ignore", "pit", "stryker", "stryker-js")) {
            assertEquals(emptyList<String>(), pointers(example().apply { adapter().put("ignoreMarkerDialect", dialect) }), dialect)
        }
        assertEquals(listOf("/workspaces/0/adapter/ignoreMarkerDialect"), pointers(example().apply { adapter().put("ignoreMarkerDialect", "jacoco") }))
    }

    @Test
    fun `a command given as a string is rejected`() {
        val tree = example().apply { adapter().put("run", "bash tool/mutation/run.sh") }
        assertEquals(listOf("/workspaces/0/adapter/run"), pointers(tree))
    }

    @Test
    fun `an empty argv is rejected`() {
        val tree = example().apply { adapter().putArray("run") }
        assertEquals(listOf("/workspaces/0/adapter/run"), pointers(tree))
    }

    @Test
    fun `an empty executable override is rejected`() {
        val tree = example().apply { adapter().putObject("windows").put("executable", "") }
        assertEquals(listOf("/workspaces/0/adapter/windows/executable"), pointers(tree))
    }

    @Test
    fun `an unknown capability is rejected`() {
        val tree = example().apply { (adapter()["capabilities"] as ArrayNode).add("teleport") }
        assertEquals(listOf("/workspaces/0/adapter/capabilities/6"), pointers(tree))
    }

    @Test
    fun `a Pending key in statusMap is rejected`() {
        val tree = example().apply { (workspace().at("/results/statusMap") as ObjectNode).put("Pending", "ignored") }
        assertTrue(pointers(tree).all { it.startsWith("/workspaces/0/results/statusMap") } && pointers(tree).isNotEmpty())
    }

    @Test
    fun `an unknown display value in statusMap is rejected`() {
        val tree = example().apply { (workspace().at("/results/statusMap") as ObjectNode).put("Killed", "green") }
        assertEquals(listOf("/workspaces/0/results/statusMap/Killed"), pointers(tree))
    }

    @ParameterizedTest
    @ValueSource(strings = ["timeout", "jobs", "sample"])
    fun `a zero or negative run default is rejected`(key: String) {
        val zero = example().apply { (workspace()["defaults"] as ObjectNode).put(key, 0) }
        val negative = example().apply { (workspace()["defaults"] as ObjectNode).put(key, -1) }
        assertEquals(listOf("/workspaces/0/defaults/$key"), pointers(zero))
        assertEquals(listOf("/workspaces/0/defaults/$key"), pointers(negative))
    }

    @Test
    fun `thresholds with low above high are rejected`() {
        val tree = example().apply { (workspace().at("/results/thresholds") as ObjectNode).put("low", 90) }
        assertEquals(listOf("/workspaces/0/results/thresholds"), pointers(tree))
    }

    @Test
    fun `a threshold above 100 is rejected`() {
        val tree = example().apply { (workspace().at("/results/thresholds") as ObjectNode).put("high", 101) }
        assertEquals(listOf("/workspaces/0/results/thresholds/high"), pointers(tree))
    }

    private fun withThresholds(block: ObjectNode.() -> Unit) =
        example().apply { (workspace().at("/results/thresholds") as ObjectNode).block() }

    @Test
    fun `no break means no gate and no warning`() {
        val tree = example()
        assertNull(MutationConfig.fromJson(tree).workspaces!![0].results!!.thresholds!!.`break`)
        assertEquals(emptyList<ConfigError>(), ConfigSchema.validate(tree))
        assertEquals(emptyList<ConfigError>(), ConfigSchema.warnings(tree))
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 70, 100])
    fun `a break from 0 to 100 is accepted`(value: Int) {
        assertEquals(emptyList<ConfigError>(), ConfigSchema.validate(withThresholds { put("break", value) }))
    }

    @ParameterizedTest
    @ValueSource(ints = [-1, 101])
    fun `a break outside 0 to 100 is rejected at its pointer`(value: Int) {
        assertEquals(listOf("/workspaces/0/results/thresholds/break"), pointers(withThresholds { put("break", value) }))
    }

    @Test
    fun `a break above low is valid but warned`() {
        val tree = withThresholds { put("break", 75) }
        assertEquals(emptyList<ConfigError>(), ConfigSchema.validate(tree))
        assertEquals(listOf("/workspaces/0/results/thresholds/break"), ConfigSchema.warnings(tree).map { it.pointer })
    }

    @Test
    fun `a break at or below low is not warned`() {
        assertEquals(emptyList<ConfigError>(), ConfigSchema.warnings(withThresholds { put("break", 60) }))
    }

    @Test
    fun `coveredScore must be a boolean`() {
        assertEquals(emptyList<ConfigError>(), ConfigSchema.validate(withThresholds { put("coveredScore", true) }))
        assertEquals(listOf("/workspaces/0/results/thresholds/coveredScore"), pointers(withThresholds { put("coveredScore", "yes") }))
    }

    @Test
    fun `CLI flags beat the configured gate and covered-score choice`() {
        val configured = Thresholds(high = 80, low = 60, `break` = 50, coveredScore = false)
        assertEquals(70, configured.withOverrides(breakFlag = 70).`break`)
        assertEquals(true, configured.withOverrides(coveredScoreFlag = true).coveredScore)
        assertEquals(configured, configured.withOverrides())
        assertEquals(false, Thresholds().usesCoveredScore())
        assertEquals(true, Thresholds(coveredScore = true).usesCoveredScore())
    }

    @Test
    fun `an unknown top-level key is rejected`() {
        val tree = example().apply { put("colour", "red") }
        assertEquals(listOf(""), pointers(tree))
    }

    @Test
    fun `an unknown workspace key is rejected`() {
        val tree = example().apply { workspace().put("colour", "red") }
        assertEquals(listOf("/workspaces/0"), pointers(tree))
    }

    @Test
    fun `a missing run command is rejected`() {
        val tree = example().apply { adapter().remove("run") }
        assertEquals(listOf("/workspaces/0/adapter"), pointers(tree))
    }

    @Test
    fun `an unsupported configVersion is rejected`() {
        val tree = example().apply { put("configVersion", 3) }
        assertEquals(listOf("/configVersion"), pointers(tree))
    }

    @Test
    fun `configVersion 1 and 2 are both accepted`() {
        for (v in 1..2) assertEquals(emptyList<String>(), pointers(example().apply { put("configVersion", v) }), "v$v")
    }

    @Test
    fun `a missing configVersion is rejected`() {
        val tree = example().apply { remove("configVersion") }
        assertEquals(listOf(""), pointers(tree))
    }

    @Test
    fun `every error carries a message`() {
        val tree = example().apply { put("configVersion", 3) }
        assertTrue(ConfigSchema.validate(tree).single().message.isNotBlank())
    }

    private fun ObjectNode.tests(): ObjectNode = workspace()["tests"] as ObjectNode

    @Test
    fun `a naming entry may be a string or a source and test object`() {
        val tree = example().apply {
            tests().set<JsonNode>("naming", ConfigJson.read("""["{name}_test.{ext}", {"source": "{dir}/{name}.{ext}", "test": "{dir}/{name}_test.{ext}"}]"""))
        }
        assertEquals(emptyList<ConfigError>(), ConfigSchema.validate(tree))
    }

    @Test
    fun `a naming object without its test side is rejected`() {
        val tree = example().apply { tests().set<JsonNode>("naming", ConfigJson.read("""[{"source": "{name}.{ext}"}]""")) }
        assertTrue(pointers(tree).any { it.startsWith("/workspaces/0/tests/naming/0") }, pointers(tree).toString())
    }

    @Test
    fun `an unknown naming placeholder is an error naming it`() {
        val tree = example().apply { tests().set<JsonNode>("naming", ConfigJson.read("""["{stem}_test.{ext}"]""")) }
        val error = ConfigSchema.validate(tree).single()
        assertEquals("/workspaces/0/tests/naming/0", error.pointer)
        assertTrue(error.message.contains("{stem}"), error.message)
    }

    @Test
    fun `a known preset validates and an unknown one is an error naming it`() {
        assertEquals(emptyList<ConfigError>(), ConfigSchema.validate(example().apply { tests().put("preset", "dart") }))
        val error = ConfigSchema.validate(example().apply { tests().put("preset", "cobol") }).single()
        assertEquals("/workspaces/0/tests/preset", error.pointer)
        assertTrue(error.message.contains("cobol"), error.message)
    }

    @Test
    fun `learning is on by default`() {
        assertEquals(true, BuiltInDefaults.workspace.tests!!.learn)
    }

    @Test
    fun `two workspaces with the same name are reported at the second one`() {
        val tree = example()
        val workspaces = tree["workspaces"] as ArrayNode
        workspaces.add(workspaces[0].deepCopy<JsonNode>())
        val errors = ConfigSchema.validate(tree).filter { it.message.contains("is used twice") }
        assertEquals(listOf("/workspaces/1"), errors.map { it.pointer })
    }

    @Test
    fun `a workspace name that is a path or hidden is an error at its name`() {
        listOf(".", ".-dart_mutant", "a/b", "a\\b").forEach { bad ->
            val tree = example().apply { (get("workspaces")[0] as ObjectNode).put("name", bad) }
            val errors = ConfigSchema.validate(tree).filter { "must not start with a dot" in it.message }
            assertEquals(listOf("/workspaces/0/name"), errors.map { it.pointer }, bad)
        }
        assertEquals(emptyList<ConfigError>(), ConfigSchema.validate(example().apply { (get("workspaces")[0] as ObjectNode).put("name", "app-2") }))
    }
}
