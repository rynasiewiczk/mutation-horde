package pl.rynasiewicz.mutationtesting.controller

import com.fasterxml.jackson.databind.JsonNode
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.protocol.ProtocolSchema

/** The report-schema mutant statuses, Pending included (valid only in planReady). */
enum class MutantStatus { Pending, Killed, Survived, NoCoverage, Timeout, CompileError, RuntimeError, Ignored }

data class Position(val line: Int, val column: Int)

data class Location(val start: Position, val end: Position)

/** A report-schema MutantResult; [raw] keeps the fields the controller does not model. */
data class MutantResult(
    val id: String,
    val mutatorName: String,
    val replacement: String?,
    val status: MutantStatus,
    val location: Location,
    val raw: JsonNode,
) {
    /** The adapter's `auditVerdict` text, absent from an older adapter (ADR 0027). */
    private val auditVerdictText: String? get() = raw["auditVerdict"]?.takeIf { it.isTextual }?.asText()

    /** The `auditIgnore` id of the ignore covering this mutant in an Audit run, absent from an older adapter. */
    val auditIgnore: String? get() = raw["auditIgnore"]?.takeIf { it.isTextual }?.asText()

    /** Whether the adapter sent an `auditVerdict` value this controller does not know. */
    val unknownAuditVerdict: Boolean get() = auditVerdictText?.let { AuditVerdict.of(it) == null } == true

    /**
     * The verdict in an [audit] run: null outside one or when the adapter sent none (the caller then falls back to the
     * reason text); an unknown value is [AuditVerdict.inconclusive], never a reason-text guess.
     */
    fun auditVerdict(audit: Boolean): AuditVerdict? =
        if (!audit) null else auditVerdictText?.let { AuditVerdict.of(it) ?: AuditVerdict.inconclusive }

    companion object {
        fun fromJson(node: JsonNode): MutantResult = MutantResult(
            id = node["id"].asText(),
            mutatorName = node["mutatorName"].asText(),
            replacement = node["replacement"]?.asText(),
            status = MutantStatus.valueOf(node["status"].asText()),
            location = Location(position(node["location"]["start"]), position(node["location"]["end"])),
            raw = node,
        )

        private fun position(node: JsonNode) = Position(node["line"].asInt(), node["column"].asInt())
    }
}

/** A mutant and the report file key it belongs to. */
data class FileMutant(val file: String, val mutant: MutantResult)

sealed interface AdapterEvent {
    data class PlanReady(val mutants: List<FileMutant>) : AdapterEvent
    data class MutantStarted(val id: String) : AdapterEvent
    data class MutantTested(val mutant: FileMutant) : AdapterEvent

    /** A problem the adapter reports without failing the run; [source] names where it is. */
    data class Warning(val message: String, val source: String?) : AdapterEvent {
        fun toRunWarning() = RunWarning(message, source)
    }

    /** The tests the adapter found flaky, by `killedBy` id; flaky tests only warn, they never change a status or make a run partial. */
    data class FlakyTests(val names: List<String>) : AdapterEvent

    /** [partial] is the adapter saying the run did not test everything it claims; [partialReason] says why. [unaudited] is how many ignores an audit run could not test. */
    data class RunFinished(val report: String, val partial: Boolean = false, val partialReason: String? = null, val unaudited: Int? = null) : AdapterEvent
}

/** What the readers tell the run besides events: output for the pane, and problems for the log. */
interface EventListener {
    fun event(event: AdapterEvent)
    fun output(line: String)
    fun warning(message: String)

    /** The expanded command line of a command the controller is about to start; only a console shows it. */
    fun commandLine(line: String) {}
}

/**
 * Turns one event's JSON into the domain model. An unknown type is logged and ignored, so newer
 * adapters stay usable; an invalid event is logged and the run continues; anything after
 * `runFinished` is ignored with a warning.
 */
class EventDecoder(private val listener: EventListener) {
    var finished = false
        private set

    fun decode(json: String) {
        val node = runCatching { ConfigJson.read(json) }.getOrNull()
        if (node == null || !node.isObject) return listener.warning("Ignored an event that is not a JSON object: $json")
        val type = node.path("type").asText()
        if (type !in ProtocolSchema.eventTypes) return listener.warning("Ignored an event of unknown type '$type'")
        if (finished) return listener.warning("Ignored a $type event after runFinished")
        val errors = ProtocolSchema.validateEvent(node)
        if (errors.isNotEmpty()) return listener.warning("Ignored an invalid $type event: " + errors.joinToString("; ") { "${it.pointer} ${it.message}" })
        val event = when (type) {
            "planReady" -> AdapterEvent.PlanReady(node["mutants"].map(::fileMutant))
            "mutantStarted" -> AdapterEvent.MutantStarted(node["id"].asText())
            "mutantTested" -> AdapterEvent.MutantTested(fileMutant(node))
            "warning" -> AdapterEvent.Warning(node["message"].asText(), node["source"]?.asText())
            "flakyTests" -> AdapterEvent.FlakyTests(node["names"].map { it.asText() })
            else -> AdapterEvent.RunFinished(node["report"].asText(), node["partial"]?.asBoolean() == true, node["partialReason"]?.asText(), node["unaudited"]?.asInt()).also { finished = true }
        }
        listener.event(event)
    }

    private fun fileMutant(node: JsonNode) = FileMutant(node["file"].asText(), MutantResult.fromJson(node["mutant"]))
}

/** A `warning` event as kept on a run's history entry, so the tool window can show it after the run. */
data class RunWarning(val message: String = "", val source: String? = null) {
    /** One line: `source: message`, or the message alone. */
    fun text(): String = listOfNotNull(source, message).joinToString(": ")
}
