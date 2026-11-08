package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.controller.AdapterStamp
import pl.rynasiewicz.mutationtesting.controller.AdapterTreeHash
import java.nio.file.Path

/**
 * Extracted adapters whose `.adapter-version` stamp names a version other than the one this plugin
 * bundles. The stamp is a content hash, not ordered, so any difference counts. A source-tree adapter
 * has no stamp and never gets an update. A copy edited since extraction (its files no longer hash to
 * the stamp) is flagged [Update.manualMerge], since regenerating will not overwrite it.
 */
object AdapterUpdates {
    data class Update(val workspaceRoot: Path, val adapter: String, val manualMerge: Boolean = false)

    fun find(
        workspaceRoots: List<Path>,
        descriptors: List<AdapterDescriptor>,
        bundledVersion: (AdapterDescriptor) -> String = { BundledAdapters.version(it) },
    ): List<Update> {
        val byAdapter = descriptors.distinctBy { it.adapter }
        return workspaceRoots.distinct().flatMap { root ->
            byAdapter.mapNotNull { d ->
                val read = when (val r = AdapterStamp.read(root, d.adapter)) {
                    AdapterStamp.Read.Absent -> return@mapNotNull null
                    AdapterStamp.Read.Malformed -> return@mapNotNull Update(root, d.adapter, manualMerge = true)
                    is AdapterStamp.Read.Found -> r
                }
                if (read.stamp.version == bundledVersion(d)) return@mapNotNull null
                val dir = AdapterStamp.path(root, d.adapter).parent
                Update(root, d.adapter, manualMerge = read.stamp.hash != AdapterTreeHash.of(dir, d.buildOutput))
            }
        }
    }

    /** [notice] over [find]; a check that throws is reported as its own notice rather than hidden. */
    fun check(
        workspaceRoots: List<Path>,
        descriptors: List<AdapterDescriptor>,
        bundledVersion: (AdapterDescriptor) -> String = { BundledAdapters.version(it) },
    ): String? = try {
        notice(find(workspaceRoots, descriptors, bundledVersion))
    } catch (e: Exception) {
        "Adapter update check failed: ${e.message ?: e}"
    }

    /** The Explorer's link text, or null when there is nothing to update. */
    fun notice(updates: List<Update>): String? =
        updates.groupBy { it.adapter }.map { (adapter, us) -> if (us.any { it.manualMerge }) "$adapter (manual merge needed)" else adapter }
            .takeIf { it.isNotEmpty() }?.let { "Adapter update available: ${it.joinToString(", ")}" }
}
