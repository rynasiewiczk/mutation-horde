package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.controller.AdapterStamp
import pl.rynasiewicz.mutationtesting.controller.AdapterTreeHash
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption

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
 * The new copy is staged in a sibling folder and swapped in whole; an interrupt (Stop) before the swap leaves
 * the old copy as it was.
 */
object AdapterExtraction {
    fun extract(
        workspaceRoot: Path,
        descriptor: AdapterDescriptor,
        contents: Map<String, ByteArray> = BundledAdapters.contents(descriptor.adapter),
        executables: List<String> = BundledAdapters.bundle(descriptor.adapter).executables,
        /** A seam for tests: a write that fails part-way. */
        write: (Path, ByteArray) -> Unit = { file, bytes -> Files.write(file, bytes) },
        /** A seam for tests: a rename that fails, as one blocked by an open handle on Windows does. */
        move: (Path, Path) -> Unit = { from, to -> Files.move(from, to, StandardCopyOption.ATOMIC_MOVE) },
    ): ExtractionResult {
        val stampFile = AdapterStamp.path(workspaceRoot, descriptor.adapter)
        val dir = stampFile.parent
        recoverInterruptedSwap(dir)
        val existing = AdapterTreeHash.files(dir, descriptor.buildOutput)
        when (val read = AdapterStamp.read(workspaceRoot, descriptor.adapter)) {
            AdapterStamp.Read.Absent -> if (existing.isNotEmpty()) return ExtractionResult.ManualMerge(dir, "$dir holds files but no ${AdapterStamp.FILE_NAME}")
            AdapterStamp.Read.Malformed -> return ExtractionResult.ManualMerge(dir, "$stampFile cannot be read")
            is AdapterStamp.Read.Found -> if (read.stamp.hash != AdapterTreeHash.of(dir, descriptor.buildOutput)) {
                return ExtractionResult.ManualMerge(dir, "$dir was changed since it was extracted")
            }
        }
        val files = contents.filterKeys(descriptor::extracts)
        val stamp = AdapterStamp(BundledAdapters.version(descriptor, contents), AdapterTreeHash.of(files))
        // The whole copy, stamp included, is built beside the old one and swapped in, so an interrupted
        // extraction never leaves old and new files under one stamp.
        val staging = dir.resolveSibling(dir.fileName.toString() + STAGING)
        deleteTree(staging)
        try {
            files.forEach { (relative, bytes) ->
                // Stop is an interrupt of this thread: abandon the staged copy before the swap, never half of it.
                if (Thread.currentThread().isInterrupted) throw InterruptedException("adapter extraction cancelled")
                val target = staging.resolve(relative)
                Files.createDirectories(target.parent)
                write(target, bytes)
            }
            ExecutableBits.apply(staging, executables.filter(files::containsKey))
            write(staging.resolve(AdapterStamp.FILE_NAME), (ConfigJson.mapper.writeValueAsString(mapOf("version" to stamp.version, "hash" to stamp.hash)) + "\n").toByteArray())
        } catch (e: Exception) {
            deleteTree(staging)
            throw e
        }
        val previous = dir.resolveSibling(dir.fileName.toString() + PREVIOUS)
        val hadCopy = Files.exists(dir)
        try {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("adapter extraction cancelled")
            if (hadCopy) move(dir, previous)
        } catch (e: Exception) {
            deleteTree(staging)
            throw e
        }
        try {
            move(staging, dir)
        } catch (e: Exception) {
            // Put the old copy back so the config never points at a missing adapter.
            if (hadCopy) runCatching { move(previous, dir) }.onFailure(e::addSuppressed)
            runCatching { deleteTree(staging) }.onFailure(e::addSuppressed)
            throw e
        }
        deleteTree(previous)
        return ExtractionResult.Extracted(dir, stamp)
    }

    private const val STAGING = ".staging"
    private const val PREVIOUS = ".previous"

    /** A swap cut off between its two moves left the old copy under [PREVIOUS]; it is put back, and leftovers removed. */
    private fun recoverInterruptedSwap(dir: Path) {
        val previous = dir.resolveSibling(dir.fileName.toString() + PREVIOUS)
        if (Files.exists(previous)) {
            if (Files.exists(dir)) deleteTree(previous) else Files.move(previous, dir, StandardCopyOption.ATOMIC_MOVE)
        }
        deleteTree(dir.resolveSibling(dir.fileName.toString() + STAGING))
    }

    private fun deleteTree(path: Path) {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return
        Files.walk(path).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
    }
}
