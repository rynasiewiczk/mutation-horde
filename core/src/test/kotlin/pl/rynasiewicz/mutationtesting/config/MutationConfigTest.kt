package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class MutationConfigTest {
    private fun resource(name: String): JsonNode =
        ConfigJson.read(javaClass.getResource("/configs/$name")!!.readText())

    @ParameterizedTest
    @ValueSource(strings = ["spec-example.json", "every-key.json"])
    fun `parse then write keeps every value`(name: String) {
        val tree = resource(name)
        assertEquals(tree, MutationConfig.fromJson(tree).toJson())
    }

    @Test
    fun `parsed values reach the model`() {
        val workspace = MutationConfig.fromJson(resource("spec-example.json")).workspaces!!.single()
        assertEquals("mobile/app", workspace.root)
        assertEquals(listOf("dart", "run", "tool/mutation/tree.dart"), workspace.adapter!!.listTargets)
        assertEquals(EventChannel.FILE, workspace.adapter!!.events)
        assertEquals(setOf(Capability.SAMPLE, Capability.NESTED, Capability.TEST_SELECTION, Capability.LIVE_EVENTS, Capability.FILE_TARGET, Capability.MUTANT_TIMEOUT), workspace.adapter!!.capabilities!!.toSet())
        assertEquals(mapOf(ReportStatus.RuntimeError to Display.FAILED), workspace.results!!.statusMap)
        assertEquals(120, workspace.defaults!!.timeout)
        assertEquals(mapOf("BASH" to "\${env:GIT_BASH}"), workspace.adapter!!.windows!!.env)
    }

    @Test
    fun `built-in defaults show killed and timeout as passed, untested code as failed, the rest ignored`() {
        assertEquals(
            mapOf(
                ReportStatus.Killed to Display.PASSED,
                ReportStatus.Timeout to Display.PASSED,
                ReportStatus.Survived to Display.FAILED,
                ReportStatus.NoCoverage to Display.FAILED,
                ReportStatus.CompileError to Display.IGNORED,
                ReportStatus.RuntimeError to Display.IGNORED,
                ReportStatus.Ignored to Display.IGNORED,
            ),
            BuiltInDefaults.workspace.results!!.statusMap,
        )
    }

    @Test
    fun `built-in defaults are a valid workspace fragment`() {
        assertEquals(BuiltInDefaults.tree, BuiltInDefaults.workspace.toJson())
    }

    @Test
    fun `model and schema have the same properties in both directions`() {
        val schema = ConfigJson.read(javaClass.getResource(ConfigSchema.RESOURCE)!!.readText())
        val pairs = mapOf(
            MutationConfig::class.java to "",
            Workspace::class.java to "/\$defs/workspace",
            SourceFiles::class.java to "/\$defs/workspace/properties/sources",
            TestFiles::class.java to "/\$defs/workspace/properties/tests",
            Adapter::class.java to "/\$defs/workspace/properties/adapter",
            OsOverride::class.java to "/\$defs/osOverride",
            Results::class.java to "/\$defs/workspace/properties/results",
            Thresholds::class.java to "/\$defs/workspace/properties/results/properties/thresholds",
            Storage::class.java to "/\$defs/workspace/properties/storage",
            RunDefaults::class.java to "/\$defs/workspace/properties/defaults",
            Timeouts::class.java to "/\$defs/workspace/properties/timeouts",
            Concurrency::class.java to "/\$defs/workspace/properties/concurrency",
            TreeOptions::class.java to "/\$defs/workspace/properties/tree",
            OutputOptions::class.java to "/\$defs/workspace/properties/output",
        )
        for ((type, pointer) in pairs) {
            val schemaNames = schema.at("$pointer/properties").fieldNames().asSequence().toSet()
            assertEquals(schemaNames, ConfigJson.propertyNames(type), "${type.simpleName} vs $pointer")
        }
    }
}
