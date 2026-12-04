package pl.rynasiewicz.mutationtesting.protocol

import com.fasterxml.jackson.databind.JsonNode
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import java.nio.file.Files
import java.nio.file.Path

/** One adapter, driven command by command. A command the adapter does not declare returns null. */
interface AdapterDriver {
    val capabilities: Set<Capability>
    val mutatesInPlace: Boolean
    val workspaceRoot: Path

    /** The files a `mutatesInPlace` adapter may rewrite; snapshotted before `run`. */
    val targetFiles: List<Path>

    fun prepare(): Int?
    fun listTargets(): String?

    /** The `describe` output; null when the adapter declares none. */
    fun describe(): String? = null
    fun run(): AdapterRun
    fun cleanup(): Int?
}

/** The event lines `run` emitted, in order, and its exit code. */
data class AdapterRun(val eventLines: List<String>, val exitCode: Int)

enum class ContractRule {
    EVENT_SCHEMA, UNKNOWN_EVENT_TYPE, PROTOCOL_VERSION, LIST_TARGETS_SHAPE, DESCRIBE_SHAPE, RUN_FINISHED, REPORT_SCHEMA,
    REPORT_LOCATION, UNIQUE_IDS, UNKNOWN_EVENT_ID, DUPLICATE_TESTED, PLAN_SHORTFALL, TESTED_MISMATCH,
    LIVE_EVENTS, STABLE_IDS, IN_PLACE_RESTORE,
}

enum class Severity { FAILURE, WARNING }

data class ContractFinding(val rule: ContractRule, val message: String, val severity: Severity = Severity.FAILURE)

data class ContractResult(val findings: List<ContractFinding>) {
    val failures: List<ContractFinding> get() = findings.filter { it.severity == Severity.FAILURE }
    val passed: Boolean get() = failures.isEmpty()
}

/**
 * Checks an adapter against the protocol by running it: events against the schema and the final
 * report, the report against the pinned report schema, and the capabilities that only a run can
 * prove (`liveEvents`, `stableIds`, `mutatesInPlace`).
 */
class ContractSuite {
    fun check(driver: AdapterDriver): ContractResult {
        val findings = mutableListOf<ContractFinding>()
        driver.prepare()
        driver.listTargets()?.let { checkTargets(it, findings) }
        driver.describe()?.let { checkDescribe(it, findings) }
        val snapshot = if (driver.mutatesInPlace) snapshot(driver.targetFiles) else emptyMap()
        val first = runOnce(driver, findings)
        checkRestored(snapshot, "after run", findings)
        if (Capability.STABLE_IDS in driver.capabilities && first != null) {
            val second = runOnce(driver, mutableListOf())
            if (second != null && second != first) {
                findings += ContractFinding(ContractRule.STABLE_IDS, "stableIds is declared, but two runs on unchanged input gave different ids: ${first.entries - second.entries}")
            }
        }
        driver.cleanup()
        checkRestored(snapshot, "after cleanup", findings)
        return ContractResult(findings)
    }

    private fun checkTargets(output: String, findings: MutableList<ContractFinding>) {
        val errors = parse(output)?.let(ProtocolSchema::validateTargets) ?: listOf(ProtocolError("", "not JSON"))
        errors.forEach { findings += ContractFinding(ContractRule.LIST_TARGETS_SHAPE, "listTargets output ${it.pointer}: ${it.message}") }
    }

    private fun checkDescribe(output: String, findings: MutableList<ContractFinding>) {
        val errors = parse(output)?.let(ProtocolSchema::validateDescribe) ?: listOf(ProtocolError("", "not JSON"))
        errors.forEach { findings += ContractFinding(ContractRule.DESCRIBE_SHAPE, "describe output ${it.pointer}: ${it.message}") }
    }

    /** Runs the adapter once; returns its report's mutants as identity key to id, or null when there is no valid report. */
    private fun runOnce(driver: AdapterDriver, findings: MutableList<ContractFinding>): Map<List<String>, String>? {
        val events = readEvents(driver.run().eventLines, findings)
        val finished = events.firstOrNull { it["type"].asText() == "runFinished" }
        if (finished == null) {
            findings += ContractFinding(ContractRule.RUN_FINISHED, "run ended without a runFinished event")
            return null
        }
        val report = readReport(driver.workspaceRoot.resolve(finished["report"].asText()), findings) ?: return null
        checkEventsAgainstReport(events, report, driver.capabilities, findings)
        return report.mutants.associate { (file, m) -> identity(file, m) to m["id"].asText() }
    }

    private fun readEvents(lines: List<String>, findings: MutableList<ContractFinding>): List<JsonNode> {
        var skewReported = false
        return lines.mapNotNull { line ->
        val event = parse(line)
        val type = event?.path("type")?.asText()
        when {
            event == null -> null.also { findings += ContractFinding(ContractRule.EVENT_SCHEMA, "not a JSON event: $line") }
            type !in ProtocolSchema.eventTypes -> null.also {
                findings += ContractFinding(ContractRule.UNKNOWN_EVENT_TYPE, "unknown event type '$type' ignored", Severity.WARNING)
            }
            event.has("protocolVersion") && ContractCompat.protocol(event["protocolVersion"].asInt()) is ContractCompat.Verdict.Refused -> null.also {
                if (skewReported) return@also
                skewReported = true
                findings += ContractFinding(
                    ContractRule.PROTOCOL_VERSION,
                    "event speaks protocolVersion ${event["protocolVersion"].asText()}; this controller supports ${ProtocolSchema.protocolVersion}",
                )
            }
            else -> {
                val errors = ProtocolSchema.validateEvent(event)
                errors.forEach { findings += ContractFinding(ContractRule.EVENT_SCHEMA, "$type ${it.pointer}: ${it.message}") }
                event.takeIf { errors.isEmpty() }
            }
        }
        }
    }

    private class Report(val mutants: List<Pair<String, JsonNode>>)

    private fun readReport(path: Path, findings: MutableList<ContractFinding>): Report? {
        val report = runCatching { parse(Files.readString(path)) }.getOrNull()
        if (report == null) {
            findings += ContractFinding(ContractRule.REPORT_SCHEMA, "report $path is missing or not JSON")
            return null
        }
        val errors = ProtocolSchema.validateReport(report)
        errors.forEach { findings += ContractFinding(ContractRule.REPORT_SCHEMA, "report ${it.pointer}: ${it.message}") }
        if (errors.isNotEmpty()) return null
        val mutants = report["files"].properties().flatMap { (file, result) ->
            val lines = result["source"].asText().lines().size
            result["mutants"].map { m ->
                val end = m["location"]["end"]["line"].asInt()
                if (m["location"]["start"]["line"].asInt() > lines || end > lines) {
                    findings += ContractFinding(ContractRule.REPORT_LOCATION, "mutant ${m["id"].asText()} in $file ends on line $end; the file has $lines")
                }
                file to m
            }
        }
        mutants.groupBy { it.second["id"].asText() }.filterValues { it.size > 1 }.keys.forEach {
            findings += ContractFinding(ContractRule.UNIQUE_IDS, "mutant id $it appears more than once in the report")
        }
        return Report(mutants)
    }

    private fun checkEventsAgainstReport(events: List<JsonNode>, report: Report, capabilities: Set<Capability>, findings: MutableList<ContractFinding>) {
        val byId = report.mutants.associateBy { it.second["id"].asText() }
        val planned = events.filter { it["type"].asText() == "planReady" }.flatMap { e -> e["mutants"].map { it["mutant"]["id"].asText() } }
        val shortfall = planned.filter { it !in byId }
        if (shortfall.isNotEmpty()) {
            findings += ContractFinding(ContractRule.PLAN_SHORTFALL, "${shortfall.size} planned mutant(s) missing from the report: $shortfall")
        }
        events.filter { it["type"].asText() == "mutantStarted" }.map { it["id"].asText() }.filter { it !in byId }.forEach {
            findings += ContractFinding(ContractRule.UNKNOWN_EVENT_ID, "mutantStarted id $it is not in the report")
        }
        val tested = events.filter { it["type"].asText() == "mutantTested" }
        tested.groupBy { it["mutant"]["id"].asText() }.filterValues { it.size > 1 }.keys.forEach {
            findings += ContractFinding(ContractRule.DUPLICATE_TESTED, "mutantTested for id $it arrived more than once")
        }
        tested.forEach { event ->
            val id = event["mutant"]["id"].asText()
            val (file, mutant) = byId[id] ?: return@forEach run {
                findings += ContractFinding(ContractRule.UNKNOWN_EVENT_ID, "mutantTested id $id is not in the report")
            }
            val differs = buildList {
                if (event["file"].asText() != file) add("file")
                MATCHED_FIELDS.filter { event["mutant"][it] != mutant[it] }.forEach(::add)
            }
            if (differs.isNotEmpty()) findings += ContractFinding(ContractRule.TESTED_MISMATCH, "mutantTested $id disagrees with the report on $differs")
        }
        val live = Capability.LIVE_EVENTS in capabilities
        when {
            live && tested.isEmpty() -> findings += ContractFinding(ContractRule.LIVE_EVENTS, "liveEvents is declared, but run emitted no mutantTested")
            !live && tested.isNotEmpty() -> findings += ContractFinding(ContractRule.LIVE_EVENTS, "run emits mutantTested without declaring liveEvents", Severity.WARNING)
        }
    }

    private fun identity(file: String, mutant: JsonNode) =
        listOf(file, mutant["location"].toString(), mutant["mutatorName"].asText(), mutant.path("replacement").asText())

    private fun snapshot(files: List<Path>): Map<Path, ByteArray> = files.filter(Files::exists).associateWith(Files::readAllBytes)

    private fun checkRestored(snapshot: Map<Path, ByteArray>, phase: String, findings: MutableList<ContractFinding>) {
        snapshot.filter { (path, bytes) -> !Files.exists(path) || !Files.readAllBytes(path).contentEquals(bytes) }.keys.forEach {
            findings += ContractFinding(ContractRule.IN_PLACE_RESTORE, "$it differs from its snapshot $phase")
        }
    }

    private fun parse(text: String): JsonNode? = runCatching { ConfigJson.read(text) }.getOrNull()?.takeUnless { it.isMissingNode }

    private companion object {
        val MATCHED_FIELDS = listOf("location", "mutatorName", "status")
    }
}
