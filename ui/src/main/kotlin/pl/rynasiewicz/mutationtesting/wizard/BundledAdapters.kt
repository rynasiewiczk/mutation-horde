package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.controller.AdapterTreeHash
import java.util.zip.ZipInputStream

/**
 * One reference adapter bundled into the plugin by the build's `bundleAdapters` task. [executables]
 * are the [files] to mark executable on extraction ([ExecutableBits]).
 */
data class AdapterBundle(val adapter: String, val files: List<String>, val executables: List<String>)

/** Reads the bundled reference adapters from the plugin's resources. */
object BundledAdapters {
    const val ROOT = "/bundled-adapters"

    fun names(): List<String> = ConfigJson.read(text("$ROOT/index.json")).map { it.asText() }

    fun bundle(adapter: String): AdapterBundle {
        val tree = ConfigJson.read(text("$ROOT/$adapter/bundle.json"))
        return AdapterBundle(
            adapter,
            tree["files"].map { it.asText() },
            tree["executables"]?.map { it.asText() }.orEmpty(),
        )
    }

    /** Every bundled file of [adapter], by its relative forward-slash path. */
    fun contents(adapter: String): Map<String, ByteArray> {
        val stream = BundledAdapters::class.java.getResourceAsStream("$ROOT/$adapter/files.zip")
            ?: error("$adapter has no bundled files.zip; the build's bundleAdapters task writes it")
        return ZipInputStream(stream).use { zip ->
            generateSequence { zip.nextEntry }.filterNot { it.isDirectory }.associate { it.name to zip.readBytes() }
        }
    }

    /**
     * The version an extraction of [descriptor] stamps: the [AdapterTreeHash] of only the bundled
     * files it extracts, so it equals the hash of a fresh extracted copy and ignores bundled files
     * (presets, docs) the descriptor never writes.
     */
    fun version(descriptor: AdapterDescriptor, contents: Map<String, ByteArray> = contents(descriptor.adapter)): String =
        AdapterTreeHash.of(contents.filterKeys(descriptor::extracts))

    private fun text(resource: String): String =
        (BundledAdapters::class.java.getResource(resource) ?: error("$resource is missing; the build's bundleAdapters task writes it")).readText()
}
