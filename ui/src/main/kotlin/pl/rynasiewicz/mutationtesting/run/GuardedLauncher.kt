package pl.rynasiewicz.mutationtesting.run

import pl.rynasiewicz.mutationtesting.config.LocatedError
import java.nio.file.Path

/** Starts an adapter command: an argv, launched without a shell. */
interface CommandLauncher {
    fun launch(argv: List<String>, env: Map<String, String>, workingDir: Path)
}

/**
 * The only way adapter commands start: config files can run commands, so nothing runs in an
 * untrusted project or from a config with errors. The config itself still loads and validates.
 */
class GuardedLauncher(
    private val delegate: CommandLauncher,
    private val isTrusted: () -> Boolean,
    private val configErrors: () -> List<LocatedError>,
    private val notify: (String) -> Unit,
) {
    /** Returns whether the command was started. */
    fun launch(argv: List<String>, env: Map<String, String>, workingDir: Path): Boolean {
        if (!isTrusted()) {
            notify("Mutation runs start commands from the project's config, so they stay off until you trust this project.")
            return false
        }
        val errors = configErrors()
        if (errors.isNotEmpty()) {
            notify("The mutation config has errors: " + errors.joinToString("; ") { it.message })
            return false
        }
        delegate.launch(argv, env, workingDir)
        return true
    }
}
