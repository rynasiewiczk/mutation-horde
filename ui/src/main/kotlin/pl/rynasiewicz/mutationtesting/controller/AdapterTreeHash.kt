package pl.rynasiewicz.mutationtesting.controller

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

/**
 * A content hash over an extracted adapter directory that is equal on every OS: files are taken in
 * sorted order by their forward-slash relative path, CRLF is folded to LF (a Git checkout may convert
 * either way), and the `.adapter-version` stamp is left out so writing it does not change the hash.
 */
object AdapterTreeHash {
    /** Relative forward-slash paths of the hashed files, sorted. */
    fun files(dir: Path): List<String> {
        if (!Files.isDirectory(dir)) return emptyList()
        return Files.walk(dir).use { paths ->
            paths.filter { it.isRegularFile() && it.fileName.toString() != AdapterStamp.FILE_NAME }
                .map { it.relativeTo(dir).joinToString("/") }
                .toList()
        }.sorted()
    }

    fun of(dir: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (relative in files(dir)) {
            val path = relative.toByteArray(Charsets.UTF_8)
            val content = normalise(Files.readAllBytes(dir.resolve(relative)))
            digest.update(lengthPrefix(path.size))
            digest.update(path)
            digest.update(lengthPrefix(content.size))
            digest.update(content)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun normalise(bytes: ByteArray): ByteArray {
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
