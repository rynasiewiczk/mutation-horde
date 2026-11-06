package pl.rynasiewicz.mutationtesting.report

import java.nio.file.Path

class PathEscapesWorkspace(key: String) : IllegalArgumentException("Report file '$key' resolves outside the workspace")

/**
 * Places report file keys in the workspace: `adapter.reportRoot` (a workspace-relative prefix) joined
 * with the key's `/` segments, so a key resolves to the same file on Windows and POSIX.
 */
class ReportPaths(private val workspaceRoot: Path, val reportRoot: String?) {
    private val root = workspaceRoot.toAbsolutePath().normalize()
    private val base = reportRoot.orEmpty().split('/').filter { it.isNotEmpty() }.fold(root, Path::resolve).normalize()

    fun resolve(key: String): Path {
        val path = key.split('/').filter { it.isNotEmpty() }.fold(base, Path::resolve).normalize()
        if (!path.startsWith(root)) throw PathEscapesWorkspace(key)
        return path
    }
}
