package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.networknt.schema.InputFormat
import com.networknt.schema.serialization.DefaultJsonNodeReader
import com.networknt.schema.serialization.node.JsonLocationAware
import java.nio.file.Files
import java.nio.file.Path

object ConfigFiles {
    const val COMMITTED = ".mutation-controller.json"
    const val LOCAL = ".mutation-controller.local.json"

    fun isConfigFile(name: String): Boolean = name == COMMITTED || name == LOCAL
}

/** Layer order, earliest first; a later layer wins. */
enum class LayerSource { DEFAULTS, COMMITTED, LOCAL, RUN_CONFIGURATION, DIALOG }

/** A 1-based position in a config file. */
data class FileLocation(val file: Path, val line: Int, val column: Int)

data class LocatedError(val pointer: String, val message: String, val location: FileLocation?)

/** One layer's tree; [locate] maps a pointer in [tree] to where the file sets it. */
class ConfigLayer(
    val source: LayerSource,
    val file: Path?,
    val tree: JsonNode,
    val locate: (String) -> FileLocation? = { null },
)

class LoadResult(
    /** Null whenever [errors] is not empty. */
    val config: MutationConfig?,
    val merged: JsonNode?,
    val errors: List<LocatedError>,
    val sources: ConfigSources?,
)

object ConfigLoader {
    /** Starts the one error of a project that has no config file at all. */
    const val NO_CONFIG = "No ${ConfigFiles.COMMITTED} in"

    private val reader = DefaultJsonNodeReader.builder().locationAware().build()

    /** Reads both config files under [projectRoot], merges them with the defaults and [extraLayers], and validates. */
    fun load(projectRoot: Path, extraLayers: List<ConfigLayer>): LoadResult {
        val committedFile = projectRoot.resolve(ConfigFiles.COMMITTED)
        if (!Files.isRegularFile(committedFile)) {
            return LoadResult(null, null, listOf(LocatedError("", "$NO_CONFIG $projectRoot", null)), null)
        }
        val localFile = projectRoot.resolve(ConfigFiles.LOCAL)
        val files = listOfNotNull(
            LayerSource.COMMITTED to committedFile,
            (LayerSource.LOCAL to localFile).takeIf { Files.isRegularFile(localFile) },
        )
        val layers = mutableListOf<ConfigLayer>()
        val layerErrors = mutableListOf<LocatedError>()
        for ((source, file) in files) {
            when (val read = read(source, file)) {
                is Read.Failed -> layerErrors += read.error
                is Read.Ok -> {
                    layers += read.layer
                    layerErrors += layerErrors(read.layer)
                }
            }
        }
        layerErrors += unknownWorkspaceErrors(layers)
        if (layerErrors.isNotEmpty()) return LoadResult(null, null, layerErrors, null)

        val defaults = ConfigLayer(LayerSource.DEFAULTS, null, BuiltInDefaults.tree)
        val documents = layers + extraLayers
        val merged = ConfigMerge.merge(defaults.tree, documents.map { it.tree })
        val sources = ConfigSources.attribute(merged, defaults, documents)
        val errors = ConfigSchema.validate(merged).map { error ->
            LocatedError(error.pointer, error.message, sources.origin(error.pointer)?.location)
        }
        return LoadResult(if (errors.isEmpty()) NestedRoots.assign(MutationConfig.fromJson(merged)) else null, merged, errors, sources)
    }

    private sealed interface Read {
        class Ok(val layer: ConfigLayer) : Read
        class Failed(val error: LocatedError) : Read
    }

    private fun read(source: LayerSource, file: Path): Read {
        val tree = try {
            reader.readTree(Files.readString(file), InputFormat.JSON)
        } catch (e: IllegalArgumentException) {
            // The location-aware reader wraps the parser's exception.
            val cause = e.cause as? JsonProcessingException ?: throw e
            val location = cause.location?.let { FileLocation(file, it.lineNr, it.columnNr) }
            return Read.Failed(LocatedError("", cause.originalMessage, location))
        }
        return Read.Ok(ConfigLayer(source, file, tree) { pointer -> locate(file, tree, pointer) })
    }

    private fun locate(file: Path, tree: JsonNode, pointer: String): FileLocation? {
        var current = pointer
        while (true) {
            val node = tree.at(current)
            val location = (node as? JsonLocationAware)?.tokenLocation()
            if (location != null) return FileLocation(file, location.lineNr, location.columnNr)
            if (current.isEmpty()) return null
            current = current.substringBeforeLast('/')
        }
    }

    /** The local file may only override workspaces the committed file declares, matched by name. */
    private fun unknownWorkspaceErrors(layers: List<ConfigLayer>): List<LocatedError> {
        val committed = layers.firstOrNull { it.source == LayerSource.COMMITTED } ?: return emptyList()
        val local = layers.firstOrNull { it.source == LayerSource.LOCAL } ?: return emptyList()
        val known = committed.tree.path("workspaces").mapNotNull { it.path("name").takeIf(JsonNode::isTextual)?.asText() }.toSet()
        return local.tree.path("workspaces").mapIndexedNotNull { i, workspace ->
            val name = workspace.path("name")
            val pointer = "/workspaces/$i"
            when {
                !name.isTextual -> LocatedError(pointer, "A workspace in ${ConfigFiles.LOCAL} needs a \"name\" that matches one in ${ConfigFiles.COMMITTED}", local.locate(pointer))
                name.asText() !in known -> LocatedError(pointer, "Workspace \"${name.asText()}\" is not in ${ConfigFiles.COMMITTED}; ${ConfigFiles.LOCAL} can only override existing workspaces", local.locate(pointer))
                else -> null
            }
        }
    }

    private fun layerErrors(layer: ConfigLayer): List<LocatedError> {
        val schemaErrors = ConfigSchema.validateLayer(layer.tree)
        val pathErrors = if (layer.source == LayerSource.COMMITTED) AbsolutePaths.find(layer.tree) else emptyList()
        return (schemaErrors + pathErrors).map { LocatedError(it.pointer, it.message, layer.locate(it.pointer)) }
    }
}

/** The committed file is shared, so it may hold only relative paths; machine paths go in the local file. */
internal object AbsolutePaths {
    private val absolute = Regex("""^([A-Za-z]:[\\/]|/|\\\\)""")

    /** Free text, not paths. */
    private val freeText = setOf("prompts", "output", "eventPrefix", "\$schema")

    fun find(tree: JsonNode, pointer: String = ""): List<ConfigError> = when {
        tree.isTextual && absolute.containsMatchIn(tree.asText()) ->
            listOf(ConfigError(pointer, "Absolute path \"${tree.asText()}\" in ${ConfigFiles.COMMITTED}; put machine paths in ${ConfigFiles.LOCAL}"))
        tree.isObject -> tree.properties().filter { it.key !in freeText }.flatMap { (key, value) -> find(value, "$pointer/$key") }
        tree.isArray -> tree.flatMapIndexed { i, value -> find(value, "$pointer/$i") }
        else -> emptyList()
    }
}
