package pl.rynasiewicz.mutationtesting.wizard

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission

/**
 * Restores the executable bit on extracted adapter files: the bundle is a zip written without file
 * modes, so `gradlew`/`mvnw` would otherwise extract as plain files that POSIX shells refuse to run.
 */
object ExecutableBits {
    private val execute = setOf(PosixFilePermission.OWNER_EXECUTE, PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.OTHERS_EXECUTE)

    /**
     * Adds execute permission to each of [files] (relative forward-slash paths under [dir]). Returns
     * false, changing nothing, on a file system without POSIX permissions (Windows).
     */
    fun apply(dir: Path, files: List<String>): Boolean {
        if (Files.getFileAttributeView(dir, PosixFileAttributeView::class.java) == null) return false
        for (relative in files) {
            val file = dir.resolve(relative)
            Files.setPosixFilePermissions(file, Files.getPosixFilePermissions(file) + execute)
        }
        return true
    }
}
