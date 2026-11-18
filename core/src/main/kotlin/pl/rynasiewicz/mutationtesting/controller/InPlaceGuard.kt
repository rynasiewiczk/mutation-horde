package pl.rynasiewicz.mutationtesting.controller

import com.fasterxml.jackson.databind.JsonNode
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Base64

/** Makes the target files read-only in the editor for the length of a run; the IDE wires it to its documents. */
interface EditorLock {
    fun lock(files: List<Path>)
    fun unlock(files: List<Path>)
}

sealed interface Recovery {
    data object NoJournal : Recovery
    data class Restored(val changed: List<Path>) : Recovery

    /** The journal could not be read whole; it is left on disk and nothing is written. */
    data class Corrupt(val journal: Path, val reason: String) : Recovery
}

/**
 * Guards a run of an adapter that rewrites source in place. Before `run` the target files are
 * journalled to disk (path, hash, content) and flushed, so the snapshot survives an IDE crash; on
 * every exit only files whose hash changed are rewritten, so an untouched file keeps its mtime. The
 * journal is deleted only after a full restore, which makes restoring idempotent.
 */
class InPlaceGuard(private val journal: Path) {
    @Volatile
    var invalid = false
        private set

    fun snapshot(files: List<Path>) {
        val root = ConfigJson.mapper.createObjectNode()
        val entries = root.putArray(FILES)
        files.filter(Files::exists).forEach { file ->
            val bytes = Files.readAllBytes(file)
            entries.addObject().put(PATH, file.toAbsolutePath().toString()).put(HASH, hash(bytes)).put(CONTENT, Base64.getEncoder().encodeToString(bytes))
        }
        root.put(COMPLETE, true)
        Files.createDirectories(journal.toAbsolutePath().parent)
        val temp = journal.resolveSibling(journal.fileName.toString() + TEMP_SUFFIX)
        FileChannel.open(temp, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use { channel ->
            channel.write(java.nio.ByteBuffer.wrap(ConfigJson.mapper.writeValueAsBytes(root)))
            channel.force(true)
        }
        Files.move(temp, journal, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /** Restores what changed since [snapshot]; a no-op when there is no journal. */
    fun restore(): Recovery = recover(journal)

    /**
     * Keeps a file the user saved during the run: the run becomes invalid, and the saved content goes
     * to a backup next to the file, a new one for each save, so a later save never overwrites an earlier one.
     */
    @Synchronized
    fun captureUserSave(file: Path, content: ByteArray): Path {
        invalid = true
        val name = file.fileName.toString() + BACKUP_SUFFIX
        var backup = file.resolveSibling(name)
        var index = 1
        while (Files.exists(backup)) backup = file.resolveSibling(name + "-" + ++index)
        Files.write(backup, content)
        return backup
    }

    companion object {
        private const val FILES = "files"
        private const val PATH = "path"
        private const val HASH = "sha256"
        private const val CONTENT = "content"
        private const val COMPLETE = "complete"
        private const val TEMP_SUFFIX = ".tmp"

        /** Appended to a target file's name for the copy of a user save made during a run. */
        const val BACKUP_SUFFIX = ".mutation-backup"

        /** Restores from a journal left by a run that never finished, as at project open. */
        fun recover(journal: Path): Recovery {
            if (!Files.exists(journal)) return Recovery.NoJournal
            val entries = runCatching { read(journal) }.getOrElse { return Recovery.Corrupt(journal, it.message ?: it.toString()) }
            val changed = entries.filter { (file, expected, _) -> !Files.exists(file) || hash(Files.readAllBytes(file)) != expected }
            changed.forEach { (file, _, bytes) ->
                val temp = file.resolveSibling(file.fileName.toString() + TEMP_SUFFIX)
                Files.write(temp, bytes)
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }
            Files.delete(journal)
            return Recovery.Restored(changed.map { it.first })
        }

        /** Every entry, checked against its own hash before anything is written. */
        private fun read(journal: Path): List<Triple<Path, String, ByteArray>> {
            val root: JsonNode = ConfigJson.read(Files.readString(journal))
            require(root.path(COMPLETE).asBoolean()) { "the journal was not completely written" }
            return root.path(FILES).map { entry ->
                val bytes = Base64.getDecoder().decode(entry[CONTENT].asText())
                val expected = entry[HASH].asText()
                require(hash(bytes) == expected) { "the snapshot of ${entry[PATH].asText()} does not match its hash" }
                Triple(Path.of(entry[PATH].asText()), expected, bytes)
            }
        }

        private fun hash(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
