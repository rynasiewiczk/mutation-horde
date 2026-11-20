package pl.rynasiewicz.mutationtesting.config

import java.nio.file.Path

class VariableException(message: String) : IllegalArgumentException(message)

enum class Os(val variableValue: String) {
    WINDOWS("windows"),
    MAC("mac"),
    LINUX("linux"),
    ;

    companion object {
        fun fromName(osName: String): Os = when {
            osName.startsWith("Windows", ignoreCase = true) -> WINDOWS
            osName.startsWith("Mac", ignoreCase = true) -> MAC
            else -> LINUX
        }

        fun current(): Os = fromName(System.getProperty("os.name"))
    }
}

/**
 * Expands `${name}` and `${env:NAME}` in one pass: a substituted value is never expanded again, and
 * `$${` stays a literal `${`. An argv element always expands to exactly one argument.
 */
class Variables(private val values: Map<String, String>, private val env: (String) -> String?) {
    fun expandArgv(argv: List<String>): List<String> = argv.map(::expand)

    fun expand(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            when {
                text.startsWith(ESCAPED_OPEN, i) -> {
                    out.append(OPEN)
                    i += ESCAPED_OPEN.length
                }
                text.startsWith(OPEN, i) -> {
                    val end = text.indexOf('}', i + OPEN.length)
                    if (end < 0) throw VariableException("Unclosed variable reference in: $text")
                    out.append(lookup(text.substring(i + OPEN.length, end)))
                    i = end + 1
                }
                else -> out.append(text[i++])
            }
        }
        return out.toString()
    }

    private fun lookup(name: String): String {
        if (name.startsWith(ENV_PREFIX)) {
            val variable = name.removePrefix(ENV_PREFIX)
            return env(variable) ?: throw VariableException("Environment variable $variable is not set")
        }
        if (name !in KNOWN) throw VariableException("Unknown variable \${$name}")
        return values[name] ?: throw VariableException("Variable \${$name} has no value here")
    }

    companion object {
        /** [text] such that [expand] returns it unchanged. */
        fun escape(text: String): String = text.replace(OPEN, ESCAPED_OPEN)

        private const val ENV_PREFIX = "env:"
        private const val OPEN = "\${"
        private const val ESCAPED_OPEN = "\$\${"

        val KNOWN = setOf(
            "projectRoot", "configDir", "workspaceRoot", "target", "tests", "sample",
            "timeout", "jobs", "reportPath", "eventsFile", "mutants", "os", "historyDir",
        )

        /** The variables known when a config file is read; run-time ones are added per run. */
        fun forConfigFile(configFile: Path, projectRoot: Path, os: Os, env: (String) -> String?): Variables =
            Variables(
                mapOf(
                    "projectRoot" to projectRoot.toAbsolutePath().toString(),
                    "configDir" to configFile.toAbsolutePath().parent.toString(),
                    "os" to os.variableValue,
                ),
                env,
            )
    }
}
