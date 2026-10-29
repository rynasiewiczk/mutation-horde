package spike

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.execution.testframework.TestConsoleProperties
import com.intellij.execution.testframework.sm.ServiceMessageBuilder
import com.intellij.execution.testframework.sm.runner.OutputToGeneralTestEventsConverter
import com.intellij.openapi.util.Key
import jetbrains.buildServer.messages.serviceMessages.ServiceMessageVisitor

/**
 * Adapter JSON events (lines prefixed with [PREFIX]) to SMTRunner service messages.
 * File is a suite, mutant is a test. `planReady` opens every suite up front; a
 * `mutantTested` without a prior `mutantStarted` starts and finishes its node at once.
 * Killed/Timeout pass, Survived/NoCoverage fail, the rest are ignored.
 */
class EventsConverter(framework: String, properties: TestConsoleProperties) :
    OutputToGeneralTestEventsConverter(framework, properties) {

    private val openSuites = linkedSetOf<String>()
    private val planned = mutableMapOf<String, Pair<String, JsonObject>>()
    private val started = mutableSetOf<String>()

    override fun processServiceMessages(text: String, outputType: Key<*>, visitor: ServiceMessageVisitor): Boolean {
        val line = text.trimEnd()
        if (!line.startsWith(PREFIX)) return super.processServiceMessages(text, outputType, visitor)
        val event = JsonParser.parseString(line.removePrefix(PREFIX)).asJsonObject
        for (message in translate(event)) super.processServiceMessages(message.toString(), outputType, visitor)
        return true
    }

    private fun translate(e: JsonObject): List<ServiceMessageBuilder> = when (e["type"].asString) {
        "planReady" -> buildList {
            val mutants = e["mutants"].asJsonArray.map { it.asJsonObject }
            add(ServiceMessageBuilder("testCount").addAttribute("count", mutants.size.toString()))
            for (m in mutants) {
                val file = m["file"].asString
                val mutant = m["mutant"].asJsonObject
                planned[mutant["id"].asString] = file to mutant
                suiteStarted(file)?.let(::add)
            }
        }
        "mutantStarted" -> {
            val id = e["id"].asString
            val (file, mutant) = planned[id] ?: return emptyList()
            buildList {
                suiteStarted(file)?.let(::add)
                add(testStarted(file, mutant))
                started += id
            }
        }
        "mutantTested" -> {
            val file = e["file"].asString
            val mutant = e["mutant"].asJsonObject
            val id = mutant["id"].asString
            buildList {
                suiteStarted(file)?.let(::add)
                if (started.add(id)) add(testStarted(file, mutant))
                addAll(result(mutant))
            }
        }
        "runFinished" -> openSuites.map { ServiceMessageBuilder.testSuiteFinished(it).addAttribute("nodeId", "f:$it") }
            .also { openSuites.clear() }
        else -> emptyList()
    }

    private fun suiteStarted(file: String): ServiceMessageBuilder? =
        if (!openSuites.add(file)) null
        else ServiceMessageBuilder.testSuiteStarted(file)
            .addAttribute("nodeId", "f:$file").addAttribute("parentNodeId", "0")
            .addAttribute("locationHint", "mutant://$file")

    private fun name(m: JsonObject): String {
        val start = m["location"].asJsonObject["start"].asJsonObject
        return "${m["mutatorName"]?.asString ?: "mutant"} @${start["line"].asInt}:${start["column"].asInt} -> ${m["replacement"]?.asString.orEmpty()}"
    }

    private fun testStarted(file: String, m: JsonObject): ServiceMessageBuilder {
        val start = m["location"].asJsonObject["start"].asJsonObject
        return ServiceMessageBuilder.testStarted(name(m))
            .addAttribute("nodeId", "m:${m["id"].asString}").addAttribute("parentNodeId", "f:$file")
            .addAttribute("metainfo", m["id"].asString)
            .addAttribute("locationHint", "mutant://$file:${start["line"].asInt}:${start["column"].asInt}")
    }

    private fun result(m: JsonObject): List<ServiceMessageBuilder> {
        val status = m["status"].asString
        val node = "m:${m["id"].asString}"
        val name = name(m)
        val out = ServiceMessageBuilder.testStdOut(name).addAttribute("nodeId", node)
            .addAttribute("out", "Status: $status\n${m["statusReason"]?.asString.orEmpty()}\n")
        val finished = ServiceMessageBuilder.testFinished(name).addAttribute("nodeId", node)
        return when (status) {
            "Killed", "Timeout" -> listOf(out, finished)
            "Survived", "NoCoverage" -> listOf(
                out,
                ServiceMessageBuilder.testFailed(name).addAttribute("nodeId", node)
                    .addAttribute("message", "$status: ${m["replacement"]?.asString.orEmpty()}"),
                finished,
            )
            else -> listOf(
                out,
                ServiceMessageBuilder.testIgnored(name).addAttribute("nodeId", node).addAttribute("message", status),
                finished,
            )
        }
    }

    companion object {
        const val PREFIX = "##mutation "
    }
}
