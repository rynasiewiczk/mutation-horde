package pl.rynasiewicz.mutationtesting.release

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * The local-only `-PintegrationIde=WS|RD` profile (ADR 0007) runs on the developer's own JetBrains licence, which never
 * enters the repository: no tracked `*.key` file and no text shaped like a JetBrains licence key (a ten-character
 * licence id, then the base64 of a JSON object, which starts `eyJ`). The key is never printed, so a CI log cannot hold it.
 */
class LicenceKeyScanTest {
    private val root = Path.of("..").toAbsolutePath().normalize()
    private val keyShape = Regex("""\b[A-Z0-9]{10}-eyJ[A-Za-z0-9+/=]{40,}""")

    private fun tracked(): List<String> {
        val process = ProcessBuilder("git", "ls-files", "-z").directory(root.toFile()).redirectErrorStream(true).start()
        val out = process.inputStream.readBytes().toString(Charsets.UTF_8)
        check(process.waitFor() == 0) { "git ls-files failed: $out" }
        return out.split('\u0000').filter(String::isNotEmpty)
    }

    @Test
    fun `the key shape matches a synthetic key and not ordinary text`() {
        assertTrue(keyShape.containsMatchIn("SYNTHETIC1-eyJ" + "A".repeat(60) + "-sig"))
        assertTrue(!keyShape.containsMatchIn("MUTATION_IT_LICENSE names the licence key file; ABCDEFGHIJ-eyJshort"))
    }

    @Test
    fun `no tracked file is or holds a JetBrains licence key`() {
        val files = tracked()
        assertTrue(files.size > 100, "git ls-files listed ${files.size} files")
        val keyFiles = files.filter { it.endsWith(".key") }
        assertTrue(keyFiles.isEmpty(), "licence key files are tracked: $keyFiles")
        val holding = files.map(root::resolve).filter { Files.isRegularFile(it) && Files.size(it) < 5_000_000 }.filter { f ->
            // Latin-1 maps every byte to a char, so a binary or non-UTF-8 file is scanned too, never skipped.
            val text = String(Files.readAllBytes(f), Charsets.ISO_8859_1)
            keyShape.containsMatchIn(text)
        }
        assertTrue(holding.isEmpty(), "text shaped like a JetBrains licence key in: ${holding.map { root.relativize(it) }}")
    }
}
