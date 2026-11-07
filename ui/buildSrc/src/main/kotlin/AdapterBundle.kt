import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Which files of a reference adapter's source tree the plugin bundles. Versions are computed by the
 * plugin per descriptor over the files it extracts (BundledAdapters.version), not here.
 */
object AdapterBundle {
    /**
     * Path segments never bundled: build output, tool caches and tests. Written into the plugin
     * resources as `bundled-adapters/excluded-segments.json`, which AdapterTreeHash reads, so the
     * bundle and the extracted-adapter hash skip the same directories.
     */
    val excludedSegments = setOf("build", "target", ".dart_tool", ".gradle", ".kotlin", ".intellijPlatform", ".idea", "test")

    /** Relative forward-slash paths of the bundled files, sorted. */
    fun files(sourceDir: File): List<String> = sourceDir.walkTopDown()
        .onEnter { it == sourceDir || it.name !in excludedSegments }
        .filter { it.isFile }
        .map { it.relativeTo(sourceDir).invariantSeparatorsPath }
        .sorted()
        .toList()

    /**
     * The [files] that start with a `#!` shebang, which extraction marks executable on POSIX. Read
     * from content rather than the file mode, which a Windows checkout does not carry.
     */
    fun executables(sourceDir: File, files: List<String>): List<String> = files.filter { relative ->
        sourceDir.resolve(relative).inputStream().use { it.readNBytes(2) }.contentEquals(byteArrayOf('#'.code.toByte(), '!'.code.toByte()))
    }

    /** Zips [files] of [sourceDir] into [zip]; a fixed entry time keeps the zip byte-identical between builds. */
    fun writeZip(sourceDir: File, files: List<String>, zip: File) {
        ZipOutputStream(zip.outputStream()).use { out ->
            for (file in files) {
                out.putNextEntry(ZipEntry(file).apply { time = 0 })
                sourceDir.resolve(file).inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
        }
    }
}
