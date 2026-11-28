package pl.rynasiewicz.mutationtesting.protocol

import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import pl.rynasiewicz.mutationtesting.config.ConfigJson

/** Small, valid protocol documents that tests copy and break one field at a time. */
object ProtocolFixtures {
    const val FILE = "lib/a.dart"
    private const val SOURCE = "int a() => 1 + 2;\nint b() => 3;\nint c() => 4;\n"

    fun mutant(id: String, line: Int, status: String, replacement: String = "x"): ObjectNode = ConfigJson.read(
        """{"id":"$id","mutatorName":"ArithmeticOperator","replacement":"$replacement","status":"$status",
            "location":{"start":{"line":$line,"column":1},"end":{"line":$line,"column":4}}}""",
    ) as ObjectNode

    fun report(schemaVersion: String = "2", vararg mutants: ObjectNode = defaultMutants()): ObjectNode {
        val report = ConfigJson.read(
            """{"schemaVersion":"$schemaVersion","thresholds":{"high":80,"low":60},
                "files":{"$FILE":{"language":"dart","source":${ConfigJson.mapper.writeValueAsString(SOURCE)},"mutants":[]}}}""",
        ) as ObjectNode
        val list = report["files"][FILE]["mutants"] as ArrayNode
        mutants.forEach { list.add(it) }
        return report
    }

    fun defaultMutants() = arrayOf(mutant("1", 1, "Killed"), mutant("2", 2, "Survived"))

    fun planReady(vararg mutants: ObjectNode): ObjectNode {
        val event = ConfigJson.read("""{"type":"planReady","mutants":[]}""") as ObjectNode
        mutants.forEach { m ->
            val pending = m.deepCopy().put("status", "Pending")
            event.withArray("mutants").addObject().put("file", FILE).set<ObjectNode>("mutant", pending)
        }
        return event
    }

    fun mutantStarted(id: String): ObjectNode = ConfigJson.read("""{"type":"mutantStarted","id":"$id"}""") as ObjectNode

    fun mutantTested(mutant: ObjectNode): ObjectNode =
        (ConfigJson.read("""{"type":"mutantTested","file":"$FILE"}""") as ObjectNode).also { it.set<ObjectNode>("mutant", mutant.deepCopy()) }

    fun warning(message: String, source: String? = null): ObjectNode =
        (ConfigJson.read("{\"type\":\"warning\"}") as ObjectNode).put("message", message).also { if (source != null) it.put("source", source) }

    fun flakyTests(vararg names: String): ObjectNode =
        (ConfigJson.read("{\"type\":\"flakyTests\"}") as ObjectNode).also { node -> node.putArray("names").also { a -> names.forEach(a::add) } }

    fun runFinished(report: String): ObjectNode = ConfigJson.read("""{"type":"runFinished","report":"$report"}""") as ObjectNode

    fun partialRunFinished(report: String, partial: Any, reason: String? = null): ObjectNode =
        runFinished(report).also {
            when (partial) {
                is Boolean -> it.put("partial", partial)
                else -> it.put("partial", partial.toString())
            }
            if (reason != null) it.put("partialReason", reason)
        }
}
