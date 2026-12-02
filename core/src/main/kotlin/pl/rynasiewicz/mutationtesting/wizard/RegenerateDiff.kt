package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.JsonNode
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigLayers
import pl.rynasiewicz.mutationtesting.config.ConfigVersionGuard
import pl.rynasiewicz.mutationtesting.controller.AdapterStamp
import pl.rynasiewicz.mutationtesting.controller.AdapterTreeHash
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.Path

/**
 * One file the wizard would write; [before] is null for a new file, [after] null for a removed one.
 * A [binary] file's sides read "binary, N bytes" instead of its content.
 */
data class FileChange(val path: Path, val before: String?, val after: String?, val binary: Boolean = false)

/** An adapter the wizard extracts into [workspaceRoot], with the bundled [contents] it would write. */
data class AdapterTarget(
    val workspaceRoot: Path,
    val descriptor: AdapterDescriptor,
    val contents: Map<String, ByteArray> = BundledAdapters.contents(descriptor.adapter),
)

/** An extracted adapter that no longer matches its stamp; the bundled version is merged by hand, never written. */
data class ManualMerge(val adapter: String, val dir: Path, val reason: String, val files: List<String> = emptyList()) {
    /** How to merge: each local file to compare and the bundled resource it differs from. */
    fun note(): String {
        val head = "$adapter: $reason. Merge by hand"
        if (files.isEmpty()) return "$head: compare $dir with the plugin's bundled ${BundledAdapters.ROOT}/$adapter/files.zip."
        val pairs = files.joinToString("; ") { "compare ${dir.resolve(it)} with the bundled ${BundledAdapters.ROOT}/$adapter/$it" }
        return "$head: $pairs."
    }
}

/** Whether the Preview step is still probing prerequisites; the spinner shows only while [PROBING]. */
enum class PrerequisiteProbe {
    PROBING, DONE, FAILED;

    val spinnerVisible: Boolean get() = this == PROBING
}

/**
 * What a re-run would change, computed before anything is written: the config files and extracted
 * adapter files that differ, warnings for a renamed workspace or a moved root, and adapters left to a
 * manual merge. Refused when an existing config file is newer than this plugin or unreadable.
 */
object RegenerateDiff {
    sealed interface Result {
        data class Refused(val message: String) : Result
        data class Preview(val changes: List<FileChange>, val warnings: List<String>, val manualMerges: List<ManualMerge>) : Result
    }

    /** The text of a config file, in [previous]'s indent when it has one. */
    fun render(config: JsonNode, previous: String? = null): String = ConfigLayers.render(config, previous)

    fun plan(configDir: Path, generated: GeneratedConfig, adapters: List<AdapterTarget>): Result {
        val committed = configDir.resolve(ConfigFiles.COMMITTED)
        val local = configDir.resolve(ConfigFiles.LOCAL)
        for (file in listOf(committed, local)) {
            val decision = ConfigVersionGuard.check(file)
            if (decision is ConfigVersionGuard.Decision.Refused) return Result.Refused(decision.message)
        }
        val changes = mutableListOf<FileChange>()
        configChange(committed, generated.committed)?.let(changes::add)
        configChange(local, generated.local)?.let(changes::add)
        val warnings = readTree(committed)?.let { workspaceWarnings(it, generated.committed) }.orEmpty()
        val merges = mutableListOf<ManualMerge>()
        for (target in adapters.distinctBy { it.workspaceRoot to it.descriptor.adapter }) {
            val merge = manualMerge(target)
            if (merge != null) merges += merge else changes += adapterChanges(target)
        }
        return Result.Preview(changes, warnings, merges)
    }

    private fun readTree(file: Path): JsonNode? = if (Files.isRegularFile(file)) ConfigJson.read(Files.readString(file)) else null

    /** Compared as JSON so formatting alone is not a change. */
    private fun configChange(file: Path, generated: JsonNode): FileChange? {
        val text = if (Files.isRegularFile(file)) Files.readString(file) else null
        if (text?.let(ConfigJson::read) == generated) return null
        return FileChange(file, text, render(generated, text))
    }

    private fun workspaceWarnings(existing: JsonNode, generated: JsonNode): List<String> {
        fun roots(config: JsonNode) = config.path("workspaces").associate { it.path("name").asText() to it.path("root").asText() }
        val before = roots(existing)
        val after = roots(generated)
        val warnings = mutableListOf<String>()
        for ((name, root) in before) {
            val now = after[name]
            when {
                now != null && now != root -> warnings += "Workspace '$name' root changes from '$root' to '$now'; its mutation history no longer applies."
                now == null -> {
                    val renamed = after.entries.firstOrNull { it.value == root && it.key !in before }
                    warnings += if (renamed != null) {
                        "Workspace '$name' is renamed to '${renamed.key}'; its mutation history no longer applies."
                    } else {
                        "Workspace '$name' is removed; its mutation history is no longer used."
                    }
                }
            }
        }
        return warnings
    }

    private fun change(file: Path, before: ByteArray?, after: ByteArray?): FileChange {
        val texts = listOfNotNull(before, after).map(::utf8)
        if (texts.any { it == null }) return FileChange(file, before?.let(::size), after?.let(::size), binary = true)
        return FileChange(file, before?.let(::utf8), after?.let(::utf8))
    }

    private fun size(bytes: ByteArray) = "binary, ${bytes.size} bytes"

    /** Strict UTF-8 without NUL; null when the bytes are not text. */
    private fun utf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString().takeUnless { '\u0000' in it }
    } catch (_: CharacterCodingException) {
        null
    }

    private fun manualMerge(target: AdapterTarget): ManualMerge? {
        val adapter = target.descriptor.adapter
        val dir = AdapterStamp.path(target.workspaceRoot, adapter).parent
        val reason = when (val read = AdapterStamp.read(target.workspaceRoot, adapter)) {
            AdapterStamp.Read.Absent -> if (AdapterTreeHash.files(dir, target.descriptor.buildOutput).isNotEmpty()) "$dir holds files but no ${AdapterStamp.FILE_NAME}" else null
            AdapterStamp.Read.Malformed -> "${AdapterStamp.path(target.workspaceRoot, adapter)} cannot be read"
            is AdapterStamp.Read.Found -> if (read.stamp.hash != AdapterTreeHash.of(dir, target.descriptor.buildOutput)) "$dir was changed since it was extracted" else null
        }
        return reason?.let { ManualMerge(adapter, dir, it, differingFiles(target, dir)) }
    }

    private fun differingFiles(target: AdapterTarget, dir: Path): List<String> =
        target.contents.filterKeys(target.descriptor::extracts).filter { (relative, bytes) ->
            val file = dir.resolve(relative)
            !Files.isRegularFile(file) || !AdapterTreeHash.normalise(Files.readAllBytes(file)).contentEquals(AdapterTreeHash.normalise(bytes))
        }.keys.sorted()

    private fun adapterChanges(target: AdapterTarget): List<FileChange> {
        val dir = AdapterStamp.path(target.workspaceRoot, target.descriptor.adapter).parent
        val wanted = target.contents.filterKeys(target.descriptor::extracts)
        val existing = AdapterTreeHash.files(dir, target.descriptor.buildOutput).toSet()
        val updated = wanted.mapNotNull { (relative, bytes) ->
            val file = dir.resolve(relative)
            val before = if (relative in existing) Files.readAllBytes(file) else null
            if (before != null && AdapterTreeHash.normalise(before).contentEquals(AdapterTreeHash.normalise(bytes))) null else change(file, before, bytes)
        }
        val removed = (existing - wanted.keys).map { change(dir.resolve(it), Files.readAllBytes(dir.resolve(it)), null) }
        return (updated + removed).sortedBy { it.path }
    }
}
