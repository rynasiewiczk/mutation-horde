package pl.rynasiewicz.mutationtesting.integration

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/** The controller's stored runs of a project: `<run>.json` and its `<run>.json.entry.json` history entry. */
class RunStore(private val project: Path) {
    private val dir: Path get() = project.resolve("reports/mutation/runs")

    fun files(): List<Path> = if (Files.isDirectory(dir)) Files.list(dir).use { it.toList() } else emptyList()

    fun reports(): List<Path> = files().filter { val n = it.fileName.toString(); n.endsWith(".json") && !n.endsWith(".entry.json") && !n.endsWith(".attempts.json") }

    fun entries(): List<Path> = files().filter { it.fileName.toString().endsWith(".entry.json") }

    /**
     * Every stored report and history entry below `reports/` by relative path and content hash, to prove a scenario
     * changed none. The attempts file is left out: it records why an unscored run has no score and is not history.
     */
    fun snapshot(): Map<String, String> {
        val root = project.resolve("reports")
        if (!Files.isDirectory(root)) return emptyMap()
        return Files.walk(root).use { paths ->
            paths.filter { Files.isRegularFile(it) && !it.fileName.toString().endsWith(".attempts.json") }.toList().associate { root.relativize(it).toString().replace('\\', '/') to sha(it) }
        }
    }

    private fun sha(file: Path): String = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)).joinToString("") { "%02x".format(it) }
}
