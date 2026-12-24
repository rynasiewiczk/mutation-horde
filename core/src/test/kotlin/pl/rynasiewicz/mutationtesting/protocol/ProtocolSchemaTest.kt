package pl.rynasiewicz.mutationtesting.protocol

import com.fasterxml.jackson.databind.node.ObjectNode
import com.networknt.schema.SchemaLocation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.mutant
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.mutantStarted
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.mutantTested
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.planReady
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.report
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.runFinished
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.flakyTests
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures.warning

class ProtocolSchemaTest {
    private val schemaTree = ConfigJson.read(javaClass.getResource(ProtocolSchema.RESOURCE)!!.readText())

    @Test
    fun `one resource carries the protocol version, every event type, the report and the listTargets shape`() {
        assertEquals(schemaTree["protocolVersion"].asInt(), ProtocolSchema.protocolVersion)
        assertEquals(setOf("planReady", "mutantStarted", "mutantTested", "warning", "flakyTests", "runFinished"), ProtocolSchema.eventTypes)
        listOf("planReady", "mutantStarted", "mutantTested", "warning", "flakyTests", "runFinished", "adapterReport", "targets").forEach {
            assertTrue(schemaTree.path("\$defs").has(it), it)
        }
    }

    @Test
    fun `a minimal valid example of each event is accepted`() {
        listOf(planReady(mutant("1", 1, "Killed")), mutantStarted("1"), mutantTested(mutant("1", 1, "Killed")), warning("w"), warning("w", "f.json#0"), flakyTests("a", "b"), flakyTests(), runFinished("r.json"))
            .forEach { assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateEvent(it), it.toString()) }
    }

    @Test
    fun `a flakyTests event without names, with a non-array or a non-string or empty name is rejected`() {
        listOf(
            """{"type":"flakyTests"}""",
            """{"type":"flakyTests","names":"a"}""",
            """{"type":"flakyTests","names":[1]}""",
            """{"type":"flakyTests","names":[""]}""",
        ).forEach { assertTrue(ProtocolSchema.validateEvent(ConfigJson.read(it)).isNotEmpty(), it) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["id", "location", "status"])
    fun `mutantTested without a required mutant field is rejected`(field: String) {
        val event = mutantTested(mutant("1", 1, "Killed"))
        (event["mutant"] as ObjectNode).remove(field)
        assertTrue(ProtocolSchema.validateEvent(event).isNotEmpty())
    }

    @Test
    fun `warning needs a non-empty message`() {
        assertTrue(ProtocolSchema.validateEvent(warning("")).isNotEmpty())
        assertTrue(ProtocolSchema.validateEvent(warning("x").apply { remove("message") }).isNotEmpty())
    }

    @Test
    fun `runFinished accepts partial and partialReason, and a v1 event without them`() {
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateEvent(ProtocolFixtures.partialRunFinished("r.json", true, "red baseline")))
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateEvent(ProtocolFixtures.partialRunFinished("r.json", false)))
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateEvent(runFinished("r.json").put("protocolVersion", 1)))
    }

    @Test
    fun `runFinished accepts a non-negative unaudited count and older events without it, and rejects other values`() {
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateEvent(runFinished("r.json").put("unaudited", 3)))
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateEvent(runFinished("r.json").put("unaudited", 0)))
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateEvent(runFinished("r.json")))
        assertTrue(ProtocolSchema.validateEvent(runFinished("r.json").put("unaudited", -1)).isNotEmpty())
        assertTrue(ProtocolSchema.validateEvent(runFinished("r.json").put("unaudited", "3")).isNotEmpty())
    }

    @Test
    fun `runFinished rejects a non-bool partial and a non-string partialReason`() {
        assertTrue(ProtocolSchema.validateEvent(ProtocolFixtures.partialRunFinished("r.json", "yes")).isNotEmpty())
        assertTrue(ProtocolSchema.validateEvent(runFinished("r.json").put("partialReason", 3)).isNotEmpty())
    }

    @Test
    fun `runFinished without report is rejected`() {
        assertTrue(ProtocolSchema.validateEvent(ConfigJson.read("""{"type":"runFinished"}""")).isNotEmpty())
    }

    @Test
    fun `planReady accepts only Pending and mutantTested rejects Pending`() {
        val plan = planReady(mutant("1", 1, "Killed"))
        ((plan["mutants"][0] as ObjectNode)["mutant"] as ObjectNode).put("status", "Killed")
        assertTrue(ProtocolSchema.validateEvent(plan).isNotEmpty())
        assertTrue(ProtocolSchema.validateEvent(mutantTested(mutant("1", 1, "Pending"))).isNotEmpty())
    }

    @ParameterizedTest
    @ValueSource(strings = ["1", "2", "2.0"])
    fun `report schemaVersion 1 and 2 are accepted`(version: String) {
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateReport(report(version)))
    }

    @Test
    fun `a report failing the pinned report schema is rejected with the schema error`() {
        val broken = report().also { it.remove("thresholds") }
        val errors = ProtocolSchema.validateReport(broken)
        assertTrue(errors.any { "thresholds" in it.message }, errors.toString())
    }

    @Test
    fun `a report with a Pending mutant is rejected`() {
        assertTrue(ProtocolSchema.validateReport(report("2", mutant("1", 1, "Pending"))).isNotEmpty())
    }

    @ParameterizedTest
    @ValueSource(strings = ["lib\\a.dart", "/abs/a.dart", "C:/a.dart"])
    fun `report file keys with a backslash or an absolute path are rejected`(key: String) {
        val report = report()
        val files = report["files"] as ObjectNode
        files.set<ObjectNode>(key, files.remove(ProtocolFixtures.FILE))
        assertTrue(ProtocolSchema.validateReport(report).isNotEmpty(), key)
    }

    @Test
    fun `the listTargets shape is validated`() {
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateTargets(ConfigJson.read("""[{"target":"lib/a.dart","tests":["test/a_test.dart"]}]""")))
        assertTrue(ProtocolSchema.validateTargets(ConfigJson.read("""[{"target":"lib/a.dart"}]""")).isNotEmpty())
    }

    @Test
    fun `the describe shape is validated`() {
        val full = """{"adapter":{"id":"dart_mutant","version":"1.0.0"},"tool":{"name":"dart_mutant","version":"0.5.1"},"sdk":{"name":"dart","version":"3.9.0"},"mutators":["a","b"],"inputs":["/bin/dart"]}"""
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateDescribe(ConfigJson.read(full)))
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateDescribe(ConfigJson.read("""{"adapter":{"id":"a","version":"1"},"mutators":null}""")))
        assertTrue(ProtocolSchema.validateDescribe(ConfigJson.read("""{"tool":{"name":"t","version":"1"}}""")).isNotEmpty())
        // ADR 0005: unknown fields are ignored, so a later protocol's field does not reject the output.
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateDescribe(ConfigJson.read("""{"adapter":{"id":"a","version":"1"},"extra":1}""")))
    }

    @Test
    fun `describe accepts a fingerprint map of strings only`() {
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateDescribe(ConfigJson.read("""{"adapter":{"id":"a","version":"1"},"fingerprint":{"targetFramework":"net8.0"}}""")))
        assertTrue(ProtocolSchema.validateDescribe(ConfigJson.read("""{"adapter":{"id":"a","version":"1"},"fingerprint":{"n":1}}""")).isNotEmpty())
        assertTrue(ProtocolSchema.validateDescribe(ConfigJson.read("""{"adapter":{"id":"a","version":"1"},"fingerprint":["x"]}""")).isNotEmpty())
    }

    @Test
    fun `describe accepts inputGlobs as a list of strings only`() {
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateDescribe(ConfigJson.read("""{"adapter":{"id":"a","version":"1"},"inputGlobs":["**/*.csproj"]}""")))
        assertTrue(ProtocolSchema.validateDescribe(ConfigJson.read("""{"adapter":{"id":"a","version":"1"},"inputGlobs":[1]}""")).isNotEmpty())
        assertTrue(ProtocolSchema.validateDescribe(ConfigJson.read("""{"adapter":{"id":"a","version":"1"},"inputGlobs":"**/*.csproj"}""")).isNotEmpty())
    }

    @Test
    fun `schemas resolve without the context classloader, as in the IDE where it is not the plugin's`() {
        val thread = Thread.currentThread()
        val previous = thread.contextClassLoader
        thread.contextClassLoader = ClassLoader.getPlatformClassLoader()
        try {
            val factory = ProtocolSchema.newFactory()
            listOf("targets", "adapterReport", "runFinished").forEach { name ->
                factory.getSchema(SchemaLocation.of("${ProtocolSchema.id}#/\$defs/$name")).initializeValidators()
            }
        } finally {
            thread.contextClassLoader = previous
        }
    }
}
