package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.config.ConfigJson
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

/**
 * A content hash over an extracted adapter directory that is equal on every OS: files are taken in
 * sorted order by their forward-slash relative path, CRLF is folded to LF (a Git checkout may convert
 * either way), and the `.adapter-version` stamp is left out so writing it does not change the hash.
 * Directories named in [excludedSegments] (build output, tool caches) are skipped, so building or
 * resolving an extracted adapter does not mark it modified.
 */
object AdapterTreeHash {
    /** The bundle task's exclusion list, read from the resource it writes so the two cannot drift. */
    val excludedSegments: Set<String> by lazy {
        val resource = AdapterTreeHash::class.java.getResource("/bundled-adapters/excluded-segments.json")
            ?: error("bundled-adapters/excluded-segments.json is missing; the build's bundleAdapters task writes it")
        ConfigJson.read(resource.readText()).map { it.asText() }.toSet()
    }

    /** Relative forward-slash paths of the hashed files, sorted. */
    fun files(dir: Path): List<String> {
        if (!Files.isDirectory(dir)) return emptyList()
        return Files.walk(dir).use { paths ->
            paths.filter { it.isRegularFile() && it.fileName.toString() != AdapterStamp.FILE_NAME }
                .map { it.relativeTo(dir) }
                .filter { relative -> (0 until relative.nameCount - 1).none { relative.getName(it).toString() in excludedSegments } }
                .map { it.joinToString("/") }
                .toList()
        }.sorted()
    }

    fun of(dir: Path): String = of(files(dir).associateWith { Files.readAllBytes(dir.resolve(it)) })

    /**
     * The hash of [contents] keyed by relative forward-slash path, with the same rules as [of] a
     * directory, so files hashed before extraction equal the extracted tree's hash.
     */
    fun of(contents: Map<String, ByteArray>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (relative in contents.keys.sorted()) {
            val path = relative.toByteArray(Charsets.UTF_8)
            val content = normalise(contents.getValue(relative))
            digest.update(lengthPrefix(path.size))
            digest.update(path)
            digest.update(lengthPrefix(content.size))
            digest.update(content)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** CRLF folded to LF, so a checkout with `core.autocrlf` compares equal to the bundled files. */
    fun normalise(bytes: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(bytes.size)
        for (i in bytes.indices) {
            if (bytes[i] == CR && bytes.getOrNull(i + 1) == LF) continue
            out.write(bytes[i].toInt())
        }
        return out.toByteArray()
    }

    private fun lengthPrefix(n: Int) = "$n:".toByteArray(Charsets.US_ASCII)

    private const val CR = '\r'.code.toByte()
    private const val LF = '\n'.code.toByte()
}
