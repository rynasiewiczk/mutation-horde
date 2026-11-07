package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.core.JsonProcessingException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Decides whether a writer may replace a config file. A file whose `configVersion` is newer than
 * [CURRENT], or that cannot be read as a config at all, is never overwritten: its content may carry
 * keys this plugin does not understand and would silently drop.
 */
object ConfigVersionGuard {
    /** Must equal the schema's `configVersion` const. */
    const val CURRENT = 1

    sealed interface Decision {
        /** The writer may write; [version] is the `configVersion` it must write. */
        data class Allowed(val version: Int) : Decision
        data class Refused(val message: String) : Decision
    }

    fun check(file: Path): Decision {
        if (!Files.exists(file)) return Decision.Allowed(CURRENT)
        val tree = try {
            ConfigJson.read(Files.readString(file))
        } catch (e: JsonProcessingException) {
            return Decision.Refused("$file is not valid JSON (${e.originalMessage}); fix or remove it before regenerating.")
        }
        val node = tree?.get("configVersion")
        if (node == null || !node.isInt) {
            return Decision.Refused("$file has no integer configVersion; fix or remove it before regenerating.")
        }
        val found = node.asInt()
        if (found > CURRENT) {
            return Decision.Refused(
                "$file has configVersion $found, newer than the $CURRENT this plugin writes; update the plugin.",
            )
        }
        return Decision.Allowed(CURRENT)
    }
}
