package pl.rynasiewicz.mutationtesting.model

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.time.Instant

/**
 * A `lib/` folder as tool/mutation/tree.dart prints it. A [files] entry is a single Dart file with
 * related tests, modelled as a leaf node whose tests are both [nestedTests] and [ownTests], so a run,
 * its survivors and its marks work for a file exactly as they do for a folder.
 */
data class FolderNode(
    val path: String,
    /** Tests related to this folder and everything under it. */
    val nestedTests: List<String>,
    /** Tests related to this folder's own files only. */
    val ownTests: List<String>,
    val lastRun: LastRun?,
    val children: List<FolderNode>,
    /** This folder's own files that have related tests. */
    val files: List<FolderNode> = emptyList(),
    val isFile: Boolean = false,
)

data class LastRun(
    val date: Instant,
    val nested: Boolean,
    val commit: String,
    val dirty: Boolean,
    val tests: Int,
    val mutants: Int,
    val killed: Int,
    val survived: Int,
    val timeout: Int,
    val errors: Int,
    /** Percent, or null when nothing was scored. */
    val score: Int?,
    val sampled: Boolean,
    val failed: Boolean,
    val outcome: String,
    val survivors: List<Survivor>,
)

/** A mutant the tests did not kill; [file] is relative to the app root. */
data class Survivor(
    val file: String,
    val line: Int,
    val column: Int,
    val mutator: String,
    val replacement: String,
    val description: String,
)

sealed interface TreeLoad {
    data class Loaded(val root: FolderNode) : TreeLoad
    data class Failed(val message: String) : TreeLoad
}

/** Maps tree.dart's JSON; unknown fields are ignored, anything malformed is a [TreeLoad.Failed]. */
fun parseTree(text: String): TreeLoad = try {
    TreeLoad.Loaded(folder(JsonParser.parseString(text).asJsonObject))
} catch (e: RuntimeException) {
    // Gson throws JsonParseException, IllegalStateException or UnsupportedOperationException.
    TreeLoad.Failed("Could not read tree.dart output: ${e.message ?: e.javaClass.simpleName}")
}

private fun folder(o: JsonObject): FolderNode {
    val tests = o.req("tests").asJsonObject
    return FolderNode(
        path = o.req("path").asString,
        nestedTests = tests.req("nested").asJsonArray.map { it.asString },
        ownTests = tests.req("own").asJsonArray.map { it.asString },
        lastRun = o.opt("lastRun")?.asJsonObject?.let(::lastRun),
        children = o.req("children").asJsonArray.map { folder(it.asJsonObject) },
        files = o.opt("files")?.asJsonArray?.map { file(it.asJsonObject) }.orEmpty(),
    )
}

private fun file(o: JsonObject): FolderNode {
    val tests = o.req("tests").asJsonArray.map { it.asString }
    return FolderNode(
        path = o.req("path").asString,
        nestedTests = tests,
        ownTests = tests,
        lastRun = o.opt("lastRun")?.asJsonObject?.let(::lastRun),
        children = emptyList(),
        isFile = true,
    )
}

private fun lastRun(o: JsonObject) = LastRun(
    date = Instant.parse(o.req("date").asString),
    nested = o.req("nested").asBoolean,
    commit = o.req("commit").asString,
    dirty = o.req("dirty").asBoolean,
    tests = o.req("tests").asInt,
    mutants = o.req("mutants").asInt,
    killed = o.req("killed").asInt,
    survived = o.req("survived").asInt,
    timeout = o.req("timeout").asInt,
    errors = o.req("errors").asInt,
    score = o.opt("score")?.asInt,
    sampled = o.req("sampled").asBoolean,
    failed = o.req("failed").asBoolean,
    outcome = o.req("outcome").asString,
    survivors = o.req("survivors").asJsonArray.map { it.asJsonObject }.map {
        Survivor(
            file = it.req("file").asString,
            line = it.req("line").asInt,
            column = it.req("column").asInt,
            mutator = it.req("mutator").asString,
            replacement = it.req("replacement").asString,
            description = it.req("description").asString,
        )
    },
)

private fun JsonObject.opt(key: String): JsonElement? = get(key)?.takeUnless { it.isJsonNull }

private fun JsonObject.req(key: String): JsonElement =
    opt(key) ?: throw IllegalStateException("missing \"$key\"")
