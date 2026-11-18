package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.config.Adapter
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/**
 * The directory behind `${historyDir}`: state a tool keeps between runs (Stryker.NET's baseline). It lives
 * at `<workspaceRoot>/.mutation/history/<adapterId>/data` and is emptied before a run whose fingerprint
 * differs from the one that filled it, so a tool never reuses results made under another configuration.
 * A run without a fingerprint cannot prove sameness, so it starts empty too.
 */
object ToolHistoryDir {
    const val VARIABLE = "historyDir"
    private const val STAMP = ".fingerprint"
    private const val DATA = "data"

    /** Whether any command or env value of [adapter], OS overrides included, uses `${historyDir}`. */
    fun used(adapter: Adapter): Boolean {
        val commands = listOf(adapter.prepare, adapter.run, adapter.cleanup) +
            listOfNotNull(adapter.windows, adapter.unix).flatMap { listOf(it.prepare, it.run, it.cleanup) }
        val texts = commands.filterNotNull().flatten() + adapter.env.orEmpty().values
        return texts.any { it.replace("\$\${", "").contains("\${$VARIABLE}") }
    }

    /** The directory for [adapterId], emptied when [fingerprint] differs from the stored one; created if absent. */
    fun prepare(workspaceRoot: Path, adapterId: String, fingerprint: RunFingerprint?): Path {
        val base = workspaceRoot.resolve(".mutation").resolve("history").resolve(adapterId)
        val data = base.resolve(DATA)
        val stamp = base.resolve(STAMP)
        val current = fingerprint?.let(::digest)
        val stored = if (Files.isRegularFile(stamp)) Files.readString(stamp) else null
        if (current == null || current != stored) {
            Files.deleteIfExists(stamp)
            if (Files.exists(data)) data.toFile().deleteRecursively()
        }
        Files.createDirectories(data)
        if (current != null) Files.writeString(stamp, current)
        return data
    }

    /** The compared keys only; [RunFingerprint.os] is never compared. */
    private fun digest(fingerprint: RunFingerprint): String =
        MessageDigest.getInstance("SHA-256")
            .digest(fingerprint.keys.entries.joinToString("\n") { "${it.key}=${it.value}" }.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
