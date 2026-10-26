package pl.rynasiewicz.mutationtesting.settings

import java.nio.file.Path

fun MissingPath.message(): String = when (field) {
    PathField.APP_ROOT -> "App root not found: $path"
    PathField.RUN_SCRIPT -> "Run script not found: $path"
    PathField.REPORTS_DIR -> "Reports folder's parent not found: $path"
    PathField.HISTORY_FILE -> "History file's folder not found: $path"
}

fun validateGitBash(path: String, exists: (Path) -> Boolean): String? = when {
    path.isBlank() -> "Git Bash path is required"
    !exists(Path.of(path)) -> "Git Bash not found: $path"
    else -> null
}

/** A bare name is looked up on PATH at run time, so only emptiness is checked here. */
fun validateDartMutant(path: String): String? =
    if (path.isBlank()) "dart_mutant path is required" else null

fun validateTimeout(text: String): String? =
    if ((text.trim().toIntOrNull() ?: 0) > 0) null else "Timeout must be a positive whole number of seconds"

fun validateSample(text: String): String? =
    if (text.isBlank() || (text.trim().toIntOrNull() ?: 0) > 0) null
    else "Sample must be empty or a positive whole number"
