package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.wizard.AdapterDescriptors
import pl.rynasiewicz.mutationtesting.config.Capability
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
 * Jobs and parallelism are left out of the key: they mostly change speed, but an absolute per-mutant
 * timeout can classify a slow mutant differently under more contention (ADR 0027), so a run made with
 * other jobs is comparable only approximately. The timeout is part of the key only for an adapter that
 * enforces it (`mutantTimeout`); statusMap and thresholds are
 * presentation only; secrets in `adapter.env` are kept as hashes. Argv keys are taken before the
 * per-OS override (`windows`/`unix`), which only adapts the command to the OS, so history moved
 * between OSes stays fresh.
 */
object Fingerprint {
    const val PROTOCOL_VERSION = "adapter.protocolVersion"
    const val RUN_ARGV = "run.argv"
    const val PREPARE_ARGV = "prepare.argv"
    const val ADAPTER_ENV = "adapter.env"
    const val TIMEOUT = "timeout"
    const val EXCLUDES = "excludes"
    const val MANIFEST_GLOBS = "tests.manifests"
    /** Present, as `true`, only on an audit run, so an ordinary run's fingerprint is unchanged. */
    const val AUDIT = "run.audit"

    /** The mutator selection, present only when set and the adapter honours it, so a workspace without one keeps its fingerprint. */
    const val MUTATORS = "run.mutators"

    /** The baseline run count, present only when set and the adapter honours it, so a workspace without one keeps its fingerprint. */
    const val BASELINE_RUNS = "run.baselineRuns"

    /**
     * [AdapterTreeHash] of the extracted adapter, recomputed rather than read from its stamp so a
     * hand edit is seen; absent when there is no stamp (an adapter run from a source tree).
     */
    const val ADAPTER_FILES = "adapter.files"

    /**
     * Variables left as placeholders in a fingerprinted argv: their values change per run or per OS
     * without changing what is mutated (`os` stays so the OS is recorded, never compared;
     * `${jobs}` elements are dropped). `${env:NAME}` is kept by name too. Every other variable is expanded.
     */
    val ALLOWED_PLACEHOLDERS = setOf("target", "tests", "eventsFile", "timeout", "reportPath", "mutants", "sample", "os", "historyDir")
    private const val NONE = "none"

    private const val JOBS = "\${jobs}"

    /** [workspaceRoot] expands `${workspaceRoot}`; the config file sits in [projectRoot], which also expands `${configDir}`. */
    fun of(workspace: Workspace, projectRoot: Path, described: Map<String, String>, protocolVersion: Int?, os: Os, workspaceRoot: Path = projectRoot, audit: Boolean = false): RunFingerprint {
        val adapter = workspace.adapter?.forOs(os)
        val roots = mapOf("projectRoot" to root(projectRoot), "configDir" to root(projectRoot), "workspaceRoot" to root(workspaceRoot))
        val keys = described + mapOf(
            PROTOCOL_VERSION to (protocolVersion?.toString() ?: NONE),
            RUN_ARGV to argv(workspace.adapter?.run, projectRoot, roots, os),
            PREPARE_ARGV to argv(workspace.adapter?.prepare, projectRoot, roots, os),
            ADAPTER_ENV to adapter?.env.orEmpty().toSortedMap().entries.joinToString(",") { "${it.key}=${sha256(it.value)}" },
            TIMEOUT to (workspace.defaults?.timeout?.takeIf { Capability.MUTANT_TIMEOUT in workspace.adapter?.capabilities.orEmpty() }?.toString() ?: NONE),
            MANIFEST_GLOBS to ConfigJson.mapper.writeValueAsString(workspace.tests?.manifests.orEmpty()),
            EXCLUDES to sha256(ConfigJson.mapper.writeValueAsString(listOf(workspace.sources?.exclude.orEmpty(), workspace.tests?.exclude.orEmpty()))),
        )
        val auditKey = if (audit) mapOf(AUDIT to "true") else emptyMap()
        val mutators = MutatorEnv.value(workspace)?.let { mapOf(MUTATORS to sha256(it)) }.orEmpty()
        val baseline = workspace.baselineRuns?.takeIf { Capability.BASELINE_RUNS in workspace.adapter?.capabilities.orEmpty() }?.let { mapOf(BASELINE_RUNS to it.toString()) }.orEmpty()
        return RunFingerprint((keys + auditKey + mutators + baseline + adapterFiles(workspaceRoot, described[AdapterDescription.ADAPTER_ID])).toSortedMap(), os.variableValue)
    }

    private fun adapterFiles(workspaceRoot: Path, adapterId: String?): Map<String, String> {
        if (adapterId == null || adapterId == AdapterDescription.UNTRACKED) return emptyMap()
        return when (val read = AdapterStamp.read(workspaceRoot, adapterId)) {
            AdapterStamp.Read.Absent -> emptyMap()
            AdapterStamp.Read.Malformed -> mapOf(ADAPTER_FILES to AdapterDescription.UNTRACKED)
            is AdapterStamp.Read.Found -> mapOf(ADAPTER_FILES to AdapterTreeHash.of(AdapterStamp.path(workspaceRoot, adapterId).parent, AdapterDescriptors.buildOutput(adapterId)))
        }
    }

    /**
     * The argv as one string: project-root paths made relative POSIX, and every element using
     * `${jobs}` dropped together with a bare flag right before it. Which flag carries the job count
     * is the config's business, so it is recognised by the variable, never by a flag name.
     */
    private fun argv(argv: List<String>?, projectRoot: Path, roots: Map<String, String>, os: Os): String {
        if (argv == null) return NONE
        val dropped = argv.indices.filter { argv[it].contains(JOBS) }.flatMap { i ->
            val flag = argv.getOrNull(i - 1)?.takeIf { it.startsWith("-") && !it.contains("=") }
            listOfNotNull(i, flag?.let { i - 1 })
        }.toSet()
        val kept = argv.filterIndexed { i, _ -> i !in dropped }.map { rebase(expand(it, roots), root(projectRoot), os) }
        return ConfigJson.mapper.writeValueAsString(kept)
    }

    /** [arg] with each `${name}` from [values] replaced; an escaped `$${` and every other variable stay as written. */
    private fun expand(arg: String, values: Map<String, String>): String {
        val out = StringBuilder()
        var i = 0
        while (i < arg.length) {
            val escaped = arg.startsWith(ESCAPED_OPEN, i)
            val end = if (!escaped && arg.startsWith(OPEN, i)) arg.indexOf('}', i) else -1
            val value = if (end > 0) values[arg.substring(i + OPEN.length, end)] else null
            when {
                escaped -> out.append(ESCAPED_OPEN).also { i += ESCAPED_OPEN.length }
                value != null -> out.append(value).also { i = end + 1 }
                else -> out.append(arg[i++])
            }
        }
        return out.toString()
    }

    private const val OPEN = "\${"
    private const val ESCAPED_OPEN = "\$\${"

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
