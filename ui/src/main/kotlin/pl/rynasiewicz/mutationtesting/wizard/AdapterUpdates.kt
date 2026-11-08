package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.controller.AdapterStamp
import java.nio.file.Path

/**
 * Extracted adapters whose `.adapter-version` stamp names a version other than the one this plugin
 * bundles. The stamp is a content hash, not ordered, so any difference counts. A source-tree adapter
 * has no stamp and never gets an update.
 */
object AdapterUpdates {
    data class Update(val workspaceRoot: Path, val adapter: String)

    fun find(
        workspaceRoots: List<Path>,
        descriptors: List<AdapterDescriptor>,
        bundledVersion: (AdapterDescriptor) -> String = { BundledAdapters.version(it) },
    ): List<Update> {
        val byAdapter = descriptors.distinctBy { it.adapter }
        return workspaceRoots.distinct().flatMap { root ->
            byAdapter.mapNotNull { d ->
                val read = AdapterStamp.read(root, d.adapter) as? AdapterStamp.Read.Found ?: return@mapNotNull null
                if (read.stamp.version != bundledVersion(d)) Update(root, d.adapter) else null
            }
        }
    }

    /** The Explorer's link text, or null when there is nothing to update. */
    fun notice(updates: List<Update>): String? =
        updates.map { it.adapter }.distinct().takeIf { it.isNotEmpty() }?.let { "Adapter update available: ${it.joinToString(", ")}" }
}
