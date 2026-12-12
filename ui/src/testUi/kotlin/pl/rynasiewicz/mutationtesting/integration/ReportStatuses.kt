package pl.rynasiewicz.mutationtesting.integration

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.nio.file.Path

/** Status counts of a stored Stryker-schema report; the score is the controller's (Killed + Timeout over everything counted). */
class StoredReport(val json: JsonNode) {
    constructor(file: Path) : this(ObjectMapper().readTree(file.toFile()))

    /** Every mutant as (file, node). */
    fun mutants(): List<Pair<String, JsonNode>> = json["files"].properties().flatMap { (path, f) -> f["mutants"].map { path to it } }

    fun totals(): Map<String, Int> = mutants().groupingBy { it.second["status"].asText() }.eachCount()

    fun count(status: String) = totals()[status] ?: 0

    fun score(): Double {
        val detected = count("Killed") + count("Timeout")
        return detected * 100.0 / (detected + count("Survived") + count("NoCoverage"))
    }

    fun mutant(file: String, mutator: String, line: Int, replacement: String? = null): JsonNode =
        mutants().single { (path, m) ->
            path == file && m["mutatorName"].asText() == mutator && m["location"]["start"]["line"].asInt() == line &&
                (replacement == null || (m["replacement"]?.asText() ?: "") == replacement)
        }.second
}
