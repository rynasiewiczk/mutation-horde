package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.config.ConfigJson
import java.nio.file.Files
import java.nio.file.Path

/**
 * The `.adapter-version` stamp the configuration wizard writes next to an adapter it extracted: the
 * bundled adapter [version] and a [hash] over every extracted file. Only [hash] is fingerprinted, so a
 * version bump that changes no file leaves results fresh.
 */
data class AdapterStamp(val version: String, val hash: String) {
    /** What reading a stamp found: none (a source-tree adapter), a stamp, or an unreadable file. */
    sealed interface Read {
        data object Absent : Read
        data class Found(val stamp: AdapterStamp) : Read
        data object Malformed : Read
    }

    companion object {
        const val FILE_NAME = ".adapter-version"

        /** `<workspaceRoot>/.mutation/adapters/<adapterId>/.adapter-version`. */
        fun path(workspaceRoot: Path, adapterId: String): Path =
            workspaceRoot.resolve(".mutation").resolve("adapters").resolve(adapterId).resolve(FILE_NAME)

        fun read(workspaceRoot: Path, adapterId: String): Read {
            val file = path(workspaceRoot, adapterId)
            if (!Files.isRegularFile(file)) return Read.Absent
            val tree = runCatching { ConfigJson.read(Files.readString(file)) }.getOrNull() ?: return Read.Malformed
            val version = tree.get("version")?.takeIf { it.isTextual }?.asText()
            val hash = tree.get("hash")?.takeIf { it.isTextual }?.asText()?.takeIf { it.isNotEmpty() }
            return if (version == null || hash == null) Read.Malformed else Read.Found(AdapterStamp(version, hash))
        }
    }
}
