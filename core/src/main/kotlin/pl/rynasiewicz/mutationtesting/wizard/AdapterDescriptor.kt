package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.networknt.schema.JsonSchema
import com.networknt.schema.JsonSchemaFactory
import com.networknt.schema.PathType
import com.networknt.schema.SchemaValidatorsConfig
import com.networknt.schema.SpecVersion
import pl.rynasiewicz.mutationtesting.config.ConfigError
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.config.Variables
import pl.rynasiewicz.mutationtesting.discovery.Glob
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** Who runs an [Install] command: the user by hand, or the wizard after the user confirms. */
enum class RunBy { USER, WIZARD }

/** What creates a prerequisite other than the user; `setup` is a `verifySetup` command. */
enum class SatisfiedBy { SETUP }

/** How to satisfy a prerequisite: an https [docs] link and/or an install [command]. */
data class Install(val docs: String?, val command: List<String>, val windowsExecutable: String?, val runBy: RunBy) {
    /** [command] for [os] with its references expanded by [template]; empty when there is no command. */
    fun argv(template: DescriptorTemplate, os: Os): List<String> = template.argv(command, windowsExecutable, os)
}

/**
 * Tool versions from [from] (inclusive) to [before] (exclusive) that the adapter is tested with; [label] is how the
 * range reads. A version outside it only warns, unless [refuseOutsideMajor] is set and its major differs from [from]'s.
 */
data class SupportedRange(val from: String, val before: String, val label: String, val refuseOutsideMajor: Boolean = false)

/** A check the wizard reports with [hint] when it fails; [install] says how to satisfy it. */
sealed interface Prerequisite {
    val id: String
    val description: String
    val hint: String
    val install: Install?
    val satisfiedBy: SatisfiedBy?

    /** [command] prints a version; the first group of [versionPattern] is it. */
    data class Tool(
        override val id: String,
        override val description: String,
        override val hint: String,
        val command: List<String>,
        val windowsExecutable: String?,
        val versionPattern: String,
        val minVersion: String?,
        /** How long the version command may take; null uses [PrerequisiteCheck.DEFAULT_TIMEOUT]. */
        val timeout: java.time.Duration? = null,
        override val install: Install? = null,
        override val satisfiedBy: SatisfiedBy? = null,
        /** Tried in order when [command] prints no version, e.g. a global tool list after the local one. */
        val fallbackCommands: List<List<String>> = emptyList(),
        /** A version outside it only warns. */
        val supported: SupportedRange? = null,
    ) : Prerequisite

    data class File(
        override val id: String,
        override val description: String,
        override val hint: String,
        val path: String,
        override val install: Install? = null,
        override val satisfiedBy: SatisfiedBy? = null,
    ) : Prerequisite

    data class BuildFileContains(
        override val id: String,
        override val description: String,
        override val hint: String,
        /** Candidates; the first that exists is checked. */
        val files: List<String>,
        val pattern: String,
        override val install: Install? = null,
        override val satisfiedBy: SatisfiedBy? = null,
        /** The first group is a version in the file; below [minVersion] the check is Too old. Both or neither. */
        val versionPattern: String? = null,
        val minVersion: String? = null,
        /** A version outside it only warns. */
        val supported: SupportedRange? = null,
    ) : Prerequisite
}

/** [file] is a path or a glob relative to the workspace root; with a glob, the first file in path order whose [pattern] matches wins. */
data class DefaultFrom(val file: String, val pattern: String)

data class Question(
    val id: String,
    val type: String,
    val label: String,
    val default: String?,
    val defaultFrom: DefaultFrom?,
    val choices: List<String>,
    /** Asked only when [defaultFrom] finds a value; otherwise answered with an empty string. */
    val askOnlyIfFound: Boolean = false,
)

/**
 * Withdraws a marker match when [pattern] is found in one of [files] in the marker directory, or,
 * with [ancestors], in that directory or any directory above it (a module below a multi-module root).
 */
data class SkipRule(val files: List<String>, val pattern: String, val reason: String, val ancestors: Boolean = false)

/**
 * A command verification runs before the adapter's own `prepare`, in the workspace root. It runs only when one of
 * [whenFiles] exists there (no entries: always) and none of [unlessFiles] does.
 */
data class SetupCommand(
    val command: List<String>,
    val windowsExecutable: String?,
    val whenFiles: List<String> = emptyList(),
    val unlessFiles: List<String> = emptyList(),
) {
    fun applies(workspaceRoot: Path): Boolean =
        (whenFiles.isEmpty() || whenFiles.any { Files.exists(workspaceRoot.resolve(it)) }) &&
            unlessFiles.none { Files.exists(workspaceRoot.resolve(it)) }
}

/** Whether a directory is a root for a descriptor. */
sealed interface Detection {
    data object Match : Detection
    data object NoMarker : Detection
    data class Skipped(val reason: String) : Detection
}

private val GLOB_CHARS = setOf('*', '?', '[', '{')

/**
 * How an adapter honours `mutators.include`/`exclude`: [GENERATION] tells the tool which mutators to use, so an
 * excluded mutant is never generated; [PRE_TEST_FILTER] drops it after generation but before its tests run, and
 * never reports it.
 */
enum class MutatorSelectionMode(val id: String) {
    GENERATION("generation"),
    PRE_TEST_FILTER("pre-test-filter"),
    ;

    companion object {
        fun of(id: String): MutatorSelectionMode = entries.single { it.id == id }
    }
}

/** One bundled adapter as data; see `schema/adapter-descriptor.schema.json`. */
data class AdapterDescriptor(
    val id: String,
    val displayName: String,
    /** The adapter source tree and describe id; extracted to `.mutation/adapters/<adapter>/`. */
    val adapter: String,
    val markers: List<String>,
    val extractInclude: List<String>,
    val extractExclude: List<String>,
    val prerequisites: List<Prerequisite>,
    val questions: List<Question>,
    /** The workspace config template, before generation-time variables are expanded. */
    val workspace: ObjectNode,
    val skip: List<SkipRule> = emptyList(),
    val setup: List<SetupCommand> = emptyList(),
    /** Globs marking a fallback candidate when no [markers] root covers it; rooted at the candidates' common ancestor. */
    val fallbackMarkers: List<String> = emptyList(),
    /** Globs that, in a fallback candidate or any directory above it, withdraw the candidate. */
    val suppressedBy: List<String> = emptyList(),
    /** Globs of the adapter's build output and tool caches: never bundled, extracted or hashed. */
    val buildOutput: List<String> = emptyList(),
    /** Tool output folders (`StrykerOutput/`) the wizard adds to the project's `.gitignore`. */
    val gitignore: List<String> = emptyList(),
    /** How the adapter honours a mutator selection; null when it lacks the `mutatorSelection` capability. */
    val mutatorSelection: MutatorSelectionMode? = null,
    /** The adapter protocol version the adapter speaks. */
    val protocolVersion: Int = 1,
) {
    /** Whether [dir] holds a [fallbackMarkers] file. */
    fun isFallbackCandidate(dir: Path): Boolean = fallbackMarkers.any { hasFile(dir, it) }

    /** Whether a [suppressedBy] file sits in [dir] or a directory above it, up to and including [top]. */
    fun isSuppressed(dir: Path, top: Path): Boolean {
        val stop = top.toAbsolutePath().normalize()
        return generateSequence(dir.toAbsolutePath().normalize()) { if (it == stop) null else it.parent }
            .any { d -> suppressedBy.any { hasFile(d, it) } }
    }

    /** [setup] for [os], with `${adapterDir}` and `${workspaceRoot}` expanded for [workspaceRoot]. */
    fun verifySetup(workspaceRoot: Path, os: Os = Os.current()): List<List<String>> {
        val template = DescriptorTemplate(this, workspaceRoot)
        return setup.filter { it.applies(workspaceRoot) }.map { c -> template.argv(c.command, c.windowsExecutable, os) }
    }

    /** [prerequisite]'s install argv for [os], expanded like [verifySetup]; empty when it has none. */
    fun installCommand(prerequisite: Prerequisite, workspaceRoot: Path, os: Os = Os.current()): List<String> =
        prerequisite.install?.argv(DescriptorTemplate(this, workspaceRoot), os).orEmpty()

    /** Whether the bundled file at forward-slash [path] is extracted: matched by an include glob and no exclude or [buildOutput] glob. */
    fun extracts(path: String): Boolean =
        extractInclude.any { Glob.matches(it, path) } && (extractExclude + buildOutput).none { Glob.matches(it, path) }

    /** A marker in [dir] proposes it unless a [skip] rule matches; an unreadable file matches no rule. */
    fun detect(dir: Path): Detection {
        if (markers.none { hasFile(dir, it) }) return Detection.NoMarker
        val hit = skip.firstOrNull { rule ->
            val regex = Regex(rule.pattern)
            val dirs = if (rule.ancestors) generateSequence(dir.toAbsolutePath()) { it.parent } else sequenceOf(dir)
            dirs.any { d -> rule.files.any { name -> read(d.resolve(name))?.let(regex::containsMatchIn) == true } }
        }
        return hit?.let { Detection.Skipped(it.reason) } ?: Detection.Match
    }

    /** An exact name is one lookup; a glob such as `*.sln` lists [dir] and matches regular files by name. */
    private fun hasFile(dir: Path, nameOrGlob: String): Boolean {
        if (nameOrGlob.none { it in GLOB_CHARS }) return Files.isRegularFile(dir.resolve(nameOrGlob))
        return try {
            Files.newDirectoryStream(dir).use { entries ->
                entries.any { Files.isRegularFile(it) && Glob.matches(nameOrGlob, it.fileName.toString()) }
            }
        } catch (_: IOException) {
            false
        }
    }

    private fun read(file: Path): String? = try {
        if (Files.isRegularFile(file)) Files.readString(file) else null
    } catch (_: IOException) {
        null
    }
}

sealed interface DescriptorLoad {
    data class Ok(val descriptor: AdapterDescriptor) : DescriptorLoad
    data class Invalid(val errors: List<ConfigError>) : DescriptorLoad
}

object AdapterDescriptors {
    const val SCHEMA_RESOURCE = "/schema/adapter-descriptor.schema.json"

    /** Holds `index.json`, the bundled descriptor ids, and one `<id>.json` per descriptor. */
    const val RESOURCE_ROOT = "/adapters"

    /** Expanded by the wizard when it generates a workspace; the run-time config variables pass through. */
    const val ADAPTER_DIR = "adapterDir"
    const val ANSWER_PREFIX = "answer:"

    private val schema: JsonSchema by lazy {
        val config = SchemaValidatorsConfig.builder().pathType(PathType.JSON_POINTER).build()
        JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
            .getSchema(AdapterDescriptors::class.java.getResource(SCHEMA_RESOURCE)!!.readText(), config)
    }

    /**
     * The descriptors shipped with the plugin; an invalid one, or two sharing an adapter with
     * different extract sets ([extractConflicts]), is a build defect, so it throws.
     */
    fun bundled(): List<AdapterDescriptor> {
        val descriptors = ConfigJson.read(resource("$RESOURCE_ROOT/index.json")).map { id ->
            when (val loaded = parse(resource("$RESOURCE_ROOT/${id.asText()}.json"))) {
                is DescriptorLoad.Ok -> loaded.descriptor
                is DescriptorLoad.Invalid -> error("Bundled descriptor ${id.asText()} is invalid: ${loaded.errors}")
            }
        }
        extractConflicts(descriptors).firstOrNull()?.let(::error)
        return descriptors
    }

    /**
     * Descriptors of one adapter extract into the same `.mutation/adapters/<adapter>/` folder and
     * stamp it with their own version, so their include/exclude sets must be equal; otherwise the
     * folder holds the union and its hash matches neither version. One message per adapter that
     * breaks this, naming its descriptors.
     */
    fun extractConflicts(descriptors: List<AdapterDescriptor>): List<String> =
        descriptors.groupBy { it.adapter }.mapNotNull { (adapter, group) ->
            val sets = group.map { Triple(it.extractInclude.toSet(), it.extractExclude.toSet(), it.buildOutput.toSet()) }
            if (sets.distinct().size <= 1) {
                null
            } else {
                "Descriptors ${group.joinToString { it.id }} share adapter $adapter but extract different files"
            }
        }

    /** The `extract.buildOutput` of the bundled descriptors for [adapter]; empty for an adapter none describes. */
    fun buildOutput(adapter: String): List<String> =
        bundled().firstOrNull { it.adapter == adapter }?.buildOutput.orEmpty()

    private fun resource(path: String): String =
        (AdapterDescriptors::class.java.getResource(path) ?: error("$path is not bundled")).readText()

    fun parse(text: String): DescriptorLoad = try {
        parse(ConfigJson.read(text))
    } catch (e: JsonProcessingException) {
        DescriptorLoad.Invalid(listOf(ConfigError("", "Not valid JSON: ${e.originalMessage}")))
    }

    /** An audit run tests ignored mutants, so an adapter claiming `audit` must claim `ignores` too. */
    private fun capabilityErrors(tree: JsonNode): List<ConfigError> {
        val declared = tree["workspace"]["adapter"]["capabilities"].map { it.asText() }
        if ("audit" !in declared || "ignores" in declared) return emptyList()
        val id = tree["id"].asText()
        return listOf(ConfigError("/workspace/adapter/capabilities", "descriptor $id declares audit without ignores"))
    }

    fun parse(tree: JsonNode): DescriptorLoad {
        val schemaErrors = schema.validate(tree).map { ConfigError(it.instanceLocation.toString(), it.message) }
        if (schemaErrors.isNotEmpty()) return DescriptorLoad.Invalid(schemaErrors)
        val markerAdapter = tree["workspace"]?.path("adapter")
        val markerErrors = (
            listOfNotNull("set either ignoreMarker or ignoreMarkerDialect, not both".takeIf { markerAdapter?.has("ignoreMarker") == true && markerAdapter.has("ignoreMarkerDialect") }) +
                pl.rynasiewicz.mutationtesting.config.MarkerDescription.problemsOf(markerAdapter?.get("ignoreMarker"))
            ).map { ConfigError("/workspace/adapter/ignoreMarker", it) }
        if (markerErrors.isNotEmpty()) return DescriptorLoad.Invalid(markerErrors)
        val capabilityErrors = capabilityErrors(tree)
        if (capabilityErrors.isNotEmpty()) return DescriptorLoad.Invalid(capabilityErrors)
        val questions = tree["questions"].map(::question)
        val variableErrors = DescriptorTemplate.unknownVariables(tree["workspace"], "/workspace", questions.map { it.id }.toSet()) +
            tree["prerequisites"].flatMapIndexed { i, p -> DescriptorTemplate.unknownVariables(p, "/prerequisites/$i", questions.map { it.id }.toSet()) } +
            DescriptorTemplate.unknownVariables(tree.path("verifySetup"), "/verifySetup", emptySet())
        if (variableErrors.isNotEmpty()) return DescriptorLoad.Invalid(variableErrors)
        val patternErrors = tree["prerequisites"].flatMapIndexed { i, p -> p["versionPattern"]?.let { versionPatternError(it.asText(), "/prerequisites/$i/versionPattern") }.let(::listOfNotNull) }
        if (patternErrors.isNotEmpty()) return DescriptorLoad.Invalid(patternErrors)
        val buildOutput = tree["extract"]["buildOutput"].map { it.asText() }
        val outputErrors = tree["extract"]["include"].mapIndexedNotNull { i, include ->
            buildOutput.firstOrNull { Glob.matches(it, include.asText()) }?.let {
                ConfigError("/extract/include/$i", "include ${include.asText()} lies inside build output $it")
            }
        }
        if (outputErrors.isNotEmpty()) return DescriptorLoad.Invalid(outputErrors)
        val setupErrors = if (tree.path("verifySetup").isEmpty) {
            tree["prerequisites"].mapIndexedNotNull { i, p ->
                p["satisfiedBy"]?.let { ConfigError("/prerequisites/$i/satisfiedBy", "satisfiedBy setup needs a verifySetup command") }
            }
        } else {
            emptyList()
        }
        if (setupErrors.isNotEmpty()) return DescriptorLoad.Invalid(setupErrors)
        return DescriptorLoad.Ok(
            AdapterDescriptor(
                id = tree["id"].asText(),
                displayName = tree["displayName"].asText(),
                adapter = tree["adapter"].asText(),
                markers = tree["markers"].map { it.asText() },
                extractInclude = tree["extract"]["include"].map { it.asText() },
                extractExclude = tree["extract"].path("exclude").map { it.asText() },
                prerequisites = tree["prerequisites"].map(::prerequisite),
                questions = questions,
                workspace = tree["workspace"].deepCopy(),
                skip = tree.path("skip").map { rule ->
                    SkipRule(
                        rule["files"].map { it.asText() },
                        rule["pattern"].asText(),
                        rule["reason"].asText(),
                        ancestors = rule.path("ancestors").asBoolean(false),
                    )
                },
                setup = tree.path("verifySetup").map { c ->
                    SetupCommand(
                        c["command"].map { it.asText() },
                        c["windows"]?.get("executable")?.asText(),
                        c.path("whenFiles").map { it.asText() },
                        c.path("unlessFiles").map { it.asText() },
                    )
                },
                fallbackMarkers = tree.path("fallbackMarkers").map { it.asText() },
                suppressedBy = tree.path("suppressedBy").map { it.asText() },
                buildOutput = buildOutput,
                gitignore = tree.path("gitignore").map { it.asText() },
                protocolVersion = tree["protocolVersion"]?.asInt() ?: 1,
                mutatorSelection = tree["mutatorSelection"]?.let { MutatorSelectionMode.of(it.asText()) },
            ),
        )
    }

    private fun question(node: JsonNode) = Question(
        id = node["id"].asText(),
        type = node["type"].asText(),
        label = node["label"].asText(),
        default = node["default"]?.asText(),
        defaultFrom = node["defaultFrom"]?.let { DefaultFrom(it["file"].asText(), it["pattern"].asText()) },
        choices = node.path("choices").map { it.asText() },
        askOnlyIfFound = node.path("askOnlyIfFound").asBoolean(false),
    )

    private fun prerequisite(node: JsonNode): Prerequisite {
        val id = node["id"].asText()
        val description = node["description"].asText()
        val hint = node["hint"].asText()
        val install = node["install"]?.let { i ->
            Install(
                docs = i["docs"]?.asText(),
                command = i.path("command").map { it.asText() },
                windowsExecutable = i["windows"]?.get("executable")?.asText(),
                runBy = RunBy.valueOf(i["runBy"].asText().uppercase()),
            )
        }
        val satisfiedBy = node["satisfiedBy"]?.let { SatisfiedBy.SETUP }
        return when (node["kind"].asText()) {
            "tool" -> Prerequisite.Tool(
                id, description, hint,
                command = node["command"].map { it.asText() },
                windowsExecutable = node["windows"]?.get("executable")?.asText(),
                versionPattern = node["versionPattern"].asText(),
                minVersion = node["minVersion"]?.asText(),
                timeout = node["timeoutSeconds"]?.let { java.time.Duration.ofSeconds(it.asLong()) },
                install = install,
                satisfiedBy = satisfiedBy,
                fallbackCommands = node.path("fallbackCommands").map { c -> c.map { it.asText() } },
                supported = supported(node),
            )
            "file" -> Prerequisite.File(id, description, hint, node["path"].asText(), install, satisfiedBy)
            else -> Prerequisite.BuildFileContains(
                id, description, hint, node["files"].map { it.asText() }, node["pattern"].asText(), install, satisfiedBy,
                versionPattern = node["versionPattern"]?.asText(), minVersion = node["minVersion"]?.asText(), supported = supported(node),
            )
        }
    }

    private fun supported(node: JsonNode): SupportedRange? =
        node["supported"]?.let { SupportedRange(it["from"].asText(), it["before"].asText(), it["label"].asText(), it.path("refuseOutsideMajor").asBoolean(false)) }

    /** The version is the pattern's first group, so a pattern without one could never find it. */
    private fun versionPatternError(pattern: String, pointer: String): ConfigError? = try {
        if (Regex(pattern).toPattern().matcher("").groupCount() >= 1) null else ConfigError(pointer, "versionPattern needs a capture group around the version")
    } catch (e: java.util.regex.PatternSyntaxException) {
        ConfigError(pointer, "versionPattern is not a regular expression: ${e.description}")
    }
}
