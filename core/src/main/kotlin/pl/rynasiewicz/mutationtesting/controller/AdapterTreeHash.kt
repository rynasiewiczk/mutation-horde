package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.discovery.Glob
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

/**
 * A content hash over an extracted adapter directory that is equal on every OS: files are taken in
 * sorted order by their forward-slash relative path, CRLF is folded to LF (a Git checkout may convert
 * either way), and the `.adapter-version` stamp is left out so writing it does not change the hash.
 * Files matching the adapter's declared build output (its descriptors' `extract.buildOutput`, which
 * the bundle task excludes too) are skipped, so building or resolving an extracted adapter does not
 * mark it modified.
 */
object AdapterTreeHash {
    /** Relative forward-slash paths of the hashed files, sorted, leaving out [buildOutput] globs. */
    fun files(dir: Path, buildOutput: List<String>): List<String> {
        if (!Files.isDirectory(dir)) return emptyList()
        return Files.walk(dir).use { paths ->
            paths.filter { it.isRegularFile() && it.fileName.toString() != AdapterStamp.FILE_NAME }
                .map { it.relativeTo(dir) }
                .map { it.joinToString("/") }
                .filter { relative -> buildOutput.none { Glob.matches(it, relative) } }
                .toList()
        }.sorted()
    }

    fun of(dir: Path, buildOutput: List<String>): String =
        of(files(dir, buildOutput).associateWith { Files.readAllBytes(dir.resolve(it)) })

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
