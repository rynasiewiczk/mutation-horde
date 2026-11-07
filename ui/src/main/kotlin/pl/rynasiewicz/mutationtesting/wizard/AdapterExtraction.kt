package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.controller.AdapterStamp
import pl.rynasiewicz.mutationtesting.controller.AdapterTreeHash
import java.nio.file.Files
import java.nio.file.Path

sealed interface ExtractionResult {
    val dir: Path

    data class Extracted(override val dir: Path, val stamp: AdapterStamp) : ExtractionResult

    /**
     * The folder holds files that do not match a stamp (edited, deleted, or never stamped); nothing
     * was written. The user merges the bundled version by hand.
     */
    data class ManualMerge(override val dir: Path, val reason: String) : ExtractionResult
}

/**
 * Writes a descriptor's bundled adapter files to `.mutation/adapters/<adapter>/` under the workspace
 * root, with an `.adapter-version` stamp holding the bundled version and the hash of what was written.
 * An existing copy is replaced only when it still matches its stamp; otherwise it is never overwritten.
 */
object AdapterExtraction {
    fun extract(
        workspaceRoot: Path,
        descriptor: AdapterDescriptor,
        contents: Map<String, ByteArray> = BundledAdapters.contents(descriptor.adapter),
        executables: List<String> = BundledAdapters.bundle(descriptor.adapter).executables,
    ): ExtractionResult {
        val stampFile = AdapterStamp.path(workspaceRoot, descriptor.adapter)
        val dir = stampFile.parent
        val existing = AdapterTreeHash.files(dir)
        when (val read = AdapterStamp.read(workspaceRoot, descriptor.adapter)) {
            AdapterStamp.Read.Absent -> if (existing.isNotEmpty()) return ExtractionResult.ManualMerge(dir, "$dir holds files but no ${AdapterStamp.FILE_NAME}")
            AdapterStamp.Read.Malformed -> return ExtractionResult.ManualMerge(dir, "$stampFile cannot be read")
            is AdapterStamp.Read.Found -> if (read.stamp.hash != AdapterTreeHash.of(dir)) {
                return ExtractionResult.ManualMerge(dir, "$dir was changed since it was extracted")
            }
        }
        val files = contents.filterKeys(descriptor::extracts)
        // The copy matches its stamp, so every file in it was extracted and may be replaced or removed.
        (existing - files.keys).forEach { relative ->
            Files.delete(dir.resolve(relative))
            pruneEmpty(dir.resolve(relative).parent, dir)
        }
        files.forEach { (relative, bytes) ->
            val target = dir.resolve(relative)
            Files.createDirectories(target.parent)
            Files.write(target, bytes)
        }
        ExecutableBits.apply(dir, executables.filter(files::containsKey))
        val stamp = AdapterStamp(BundledAdapters.version(descriptor, contents), AdapterTreeHash.of(files))
        Files.writeString(stampFile, ConfigJson.mapper.writeValueAsString(mapOf("version" to stamp.version, "hash" to stamp.hash)) + "\n")
        return ExtractionResult.Extracted(dir, stamp)
    }

    private fun pruneEmpty(from: Path, stop: Path) {
        var current = from
        while (current != stop && Files.isDirectory(current) && Files.list(current).use { it.findAny().isEmpty }) {
            Files.delete(current)
            current = current.parent
        }
    }
}
