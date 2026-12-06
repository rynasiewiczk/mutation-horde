package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.core.JsonProcessingException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Decides whether a writer may replace a config file. A file whose `configVersion` is newer than
 * [CURRENT], or that cannot be read as a config at all, is never overwritten: its content may carry
 * keys this plugin does not understand and would silently drop.
 */
object ConfigVersionGuard {
    /** Must equal the newest value in the schema's `configVersion` enum. */
    const val CURRENT = 2

    sealed interface Decision {
        /**
         * The writer may write; [version] is the `configVersion` it must write. [migratedFrom] is the
         * older version the file had, for the diff preview to warn about; null when it was current or absent.
         */
        data class Allowed(val version: Int, val migratedFrom: Int? = null) : Decision
        data class Refused(val message: String) : Decision
    }

    /** [current] and [read] are seams for tests: no older valid version exists yet, and a locked file is hard to fake. */
    fun check(file: Path, current: Int = CURRENT, read: (Path) -> String = Files::readString): Decision {
        if (!Files.exists(file)) return Decision.Allowed(current)
        val text = try {
            read(file)
        } catch (e: IOException) {
            return Decision.Refused("$file cannot be read (${e.message ?: e.javaClass.simpleName}); fix or remove it before regenerating.")
        }
        val tree = try {
            ConfigJson.read(text)
        } catch (e: JsonProcessingException) {
            return Decision.Refused("$file is not valid JSON (${e.originalMessage}); fix or remove it before regenerating.")
        }
        val node = tree?.get("configVersion")
        if (node == null || !node.isInt || node.asInt() < 1) {
            return Decision.Refused("$file has no positive integer configVersion; add \"configVersion\": $current to it, or remove it, before regenerating.")
        }
        val found = node.asInt()
        return when {
            found > current -> Decision.Refused("$file has configVersion $found, newer than the $current this plugin writes; update the plugin.")
            found < current -> Decision.Allowed(current, migratedFrom = found)
            else -> Decision.Allowed(current)
        }
    }
}
