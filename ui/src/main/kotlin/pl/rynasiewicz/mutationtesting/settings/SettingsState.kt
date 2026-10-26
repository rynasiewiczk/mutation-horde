package pl.rynasiewicz.mutationtesting.settings

import java.nio.file.Files
import java.nio.file.Path

/** IDE-wide settings, stored in the IDE config. */
data class AppSettingsState(
    var gitBashPath: String = """C:\Program Files\Git\bin\bash.exe""",
    var dartMutantPath: String = "dart_mutant",
    var pluginZip: String = "",
) {
    fun reset() = AppSettingsState()
}

/**
 * Per-project settings, stored in `.idea/workspace.xml` so they are never committed.
 * An empty [appRoot] means the project base when it is the app, else `<project base>/mobile/app`.
 */
data class ProjectSettingsState(
    var appRoot: String = "",
    var runScript: String = "tool/mutation/run.sh",
    var reportsDir: String = "mutation-reports/runs",
    var historyFile: String = "tool/mutation/HISTORY.md",
    var defaultRecursive: Boolean = true,
    var defaultSample: String = "30",
    var timeoutSecs: Int = 120,
) {
    fun reset() = ProjectSettingsState()

    /**
     * Relative paths resolve against the app root, which itself resolves against [projectBasePath].
     * A blank [appRoot] is the project base itself when [runScript] [exists] under it (the IDE
     * project was opened at the app), else `<project base>/mobile/app`.
     */
    fun resolve(projectBasePath: String, exists: (Path) -> Boolean = Files::exists): ResolvedPaths {
        val base = Path.of(projectBasePath)
        val root = when {
            appRoot.isNotBlank() -> base.resolve(appRoot)
            exists(base.resolve(runScript)) -> base
            else -> base.resolve("mobile").resolve("app")
        }
        return ResolvedPaths(
            appRoot = root,
            runScript = root.resolve(runScript),
            reportsDir = root.resolve(reportsDir),
            historyFile = root.resolve(historyFile),
        )
    }
}

enum class PathField { APP_ROOT, RUN_SCRIPT, REPORTS_DIR, HISTORY_FILE }

data class MissingPath(val field: PathField, val path: Path)

data class ResolvedPaths(
    val appRoot: Path,
    val runScript: Path,
    val reportsDir: Path,
    val historyFile: Path,
) {
    /** Outputs are created by run.sh, so only their parent folder has to exist. */
    private fun byField() = listOf(
        PathField.APP_ROOT to appRoot,
        PathField.RUN_SCRIPT to runScript,
        PathField.REPORTS_DIR to reportsDir.parent,
        PathField.HISTORY_FILE to historyFile.parent,
    )

    /** The paths [exists] rejects, in field order. */
    fun missing(exists: (Path) -> Boolean): List<MissingPath> =
        byField().filterNot { exists(it.second) }.map { MissingPath(it.first, it.second) }
}
