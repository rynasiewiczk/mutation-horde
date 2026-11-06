package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.config.forOs
import java.nio.file.Path
import java.security.MessageDigest

/**
 * What a run depended on beyond source content, as a flat sorted map compared key by key. [os] is
 * recorded for the reader but never compared: the same config on another OS mutates the same code.
 */
data class RunFingerprint(val keys: Map<String, String> = emptyMap(), val os: String? = null)

/**
 * Builds a [RunFingerprint] before a run from the adapter's `describe` keys and the parsed config.
 * Jobs and parallelism are left out (they change speed, not results); statusMap and thresholds are
 * presentation only; secrets in `adapter.env` are kept as hashes.
 */
object Fingerprint {
    const val PROTOCOL_VERSION = "adapter.protocolVersion"
    const val RUN_ARGV = "run.argv"
    const val PREPARE_ARGV = "prepare.argv"
    const val ADAPTER_ENV = "adapter.env"
    const val TIMEOUT = "timeout"
    const val EXCLUDES = "excludes"
    private const val NONE = "none"

    private const val JOBS = "\${jobs}"

    fun of(workspace: Workspace, projectRoot: Path, described: Map<String, String>, protocolVersion: Int?, os: Os): RunFingerprint {
        val adapter = workspace.adapter?.forOs(os)
        val keys = described + mapOf(
            PROTOCOL_VERSION to (protocolVersion?.toString() ?: NONE),
            RUN_ARGV to argv(adapter?.run, projectRoot, os),
            PREPARE_ARGV to argv(adapter?.prepare, projectRoot, os),
            ADAPTER_ENV to adapter?.env.orEmpty().toSortedMap().entries.joinToString(",") { "${it.key}=${sha256(it.value)}" },
            TIMEOUT to (workspace.defaults?.timeout?.toString() ?: NONE),
            EXCLUDES to sha256(ConfigJson.mapper.writeValueAsString(listOf(workspace.sources?.exclude.orEmpty(), workspace.tests?.exclude.orEmpty()))),
        )
        return RunFingerprint(keys.toSortedMap(), os.variableValue)
    }

    /**
     * The argv as one string: project-root paths made relative POSIX, and every element using
     * `${jobs}` dropped together with a bare flag right before it. Which flag carries the job count
     * is the config's business, so it is recognised by the variable, never by a flag name.
     */
    private fun argv(argv: List<String>?, projectRoot: Path, os: Os): String {
        if (argv == null) return NONE
        val dropped = argv.indices.filter { argv[it].contains(JOBS) }.flatMap { i ->
            val flag = argv.getOrNull(i - 1)?.takeIf { it.startsWith("-") && !it.contains("=") }
            listOfNotNull(i, flag?.let { i - 1 })
        }.toSet()
        val kept = argv.filterIndexed { i, _ -> i !in dropped }.map { rebase(it, root(projectRoot), os) }
        return ConfigJson.mapper.writeValueAsString(kept)
    }

    private fun root(projectRoot: Path) = projectRoot.toAbsolutePath().normalize().toString()

    /**
     * [arg] with every occurrence of [root] that is a whole path prefix made relative POSIX: followed by
     * `/` or by a character that cannot continue a file name, so `C:/p/app` never touches `C:/p/app2`.
     * Windows paths compare case-insensitively, other systems exactly.
     */
    internal fun rebase(arg: String, root: String, os: Os): String {
        val posixRoot = root.replace('\\', '/').trimEnd('/')
        val text = arg.replace('\\', '/')
        val ignoreCase = os == Os.WINDOWS
        val out = StringBuilder()
        var from = 0
        while (true) {
            val at = text.indexOf(posixRoot, from, ignoreCase)
            if (at < 0) break
            val end = at + posixRoot.length
            val next = text.getOrNull(end)
            when {
                next == '/' -> out.append(text, from, at).also { from = end + 1 }
                next == null || !continuesName(next) -> out.append(text, from, at).append('.').also { from = end }
                else -> out.append(text, from, end).also { from = end }
            }
        }
        return out.append(text, from, text.length).toString()
    }

    private fun continuesName(c: Char) = c.isLetterOrDigit() || c == '_' || c == '.' || c == '-'

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}
