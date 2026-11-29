package pl.rynasiewicz.mutationtesting.report

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.controller.FileMutant
import pl.rynasiewicz.mutationtesting.controller.MutantResult
import pl.rynasiewicz.mutationtesting.protocol.ProtocolError
import pl.rynasiewicz.mutationtesting.protocol.ProtocolSchema

class ReportRejected(val errors: List<ProtocolError>) :
    IllegalArgumentException("The report fails the report schema: " + errors.joinToString("; ") { "${it.pointer} ${it.message}" })

data class FileReport(val language: String, val source: String, val mutants: List<MutantResult>)

/**
 * A final report as the adapter handed it over, after validation against the pinned report schema.
 * Schema versions 1 and 2 load into the same model; [raw] keeps every field the model does not name
 * (`testFiles`, `statusReason`, `coveredBy`, ...), so [toJson] gives back what was read.
 */
class MutationReport private constructor(val schemaVersion: String, val files: Map<String, FileReport>, private val raw: JsonNode) {
    val mutants: List<FileMutant> get() = files.flatMap { (file, report) -> report.mutants.map { FileMutant(file, it) } }

    /** The report's test files, by file key, when it has them. */
    val testFiles: JsonNode? get() = raw["testFiles"]

    /** The adapter says `testFiles` is not every test it ran (for PIT: the tests named in `killedBy` or `coveredBy`; a test that covers nothing is absent). */
    val testFilesIncomplete: Boolean get() = raw["testFilesIncomplete"]?.asBoolean() == true

    /** The report without the mutants [keep] rejects (given the file key); a file left with none is dropped. */
    fun retaining(keep: (String, MutantResult) -> Boolean): MutationReport {
        val kept = files.mapValues { (key, file) -> file.copy(mutants = file.mutants.filter { keep(key, it) }) }.filterValues { it.mutants.isNotEmpty() }
        return MutationReport(schemaVersion, kept, raw)
    }

    fun toJson(): JsonNode = (raw.deepCopy<ObjectNode>()).also { root ->
        val files = root.putObject("files")
        this.files.forEach { (key, file) ->
            val original = raw["files"][key] as ObjectNode
            val node = files.putObject(key).setAll<ObjectNode>(original)
            node.putArray("mutants").addAll(file.mutants.map { it.raw })
        }
    }

    companion object {
        fun read(text: String): MutationReport = read(ConfigJson.read(text))

        fun read(tree: JsonNode): MutationReport {
            val errors = ProtocolSchema.validateReport(tree)
            if (errors.isNotEmpty()) throw ReportRejected(errors)
            val files = tree["files"].properties().associate { (key, file) ->
                key to FileReport(file["language"].asText(), file["source"].asText(), file["mutants"].map(MutantResult::fromJson))
            }
            return MutationReport(tree["schemaVersion"].asText(), files, tree)
        }
    }
}
