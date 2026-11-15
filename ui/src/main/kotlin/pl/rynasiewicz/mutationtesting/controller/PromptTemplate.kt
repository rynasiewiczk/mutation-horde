package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.report.Metrics
import java.nio.file.Path

class PromptException(message: String) : IllegalArgumentException(message)

/**
 * Fills a `prompts` template. Placeholders are `{name}`, kept apart from argv's `${name}` on purpose:
 * a `${` in a prompt stays literal, and a substituted value is never expanded again.
 */
object PromptTemplate {
    private const val ARGV_OPEN = "\${"

    val PLACEHOLDERS = setOf("target", "tests", "survivors", "lastRun", "workspaceRoot")

    fun render(template: String, values: Map<String, String>): String {
        val out = StringBuilder()
        var i = 0
        while (i < template.length) {
            val c = template[i]
            if (template.startsWith(ARGV_OPEN, i)) {
                val end = template.indexOf('}', i + ARGV_OPEN.length)
                val stop = if (end < 0) template.length else end + 1
                out.append(template, i, stop)
                i = stop
            } else if (c == '{') {
                val end = template.indexOf('}', i + 1)
                if (end < 0) throw PromptException("Unclosed placeholder in prompt template: $template")
                val name = template.substring(i + 1, end)
                if (name !in PLACEHOLDERS) throw PromptException("Unknown prompt placeholder {$name}")
                out.append(values[name] ?: throw PromptException("Prompt placeholder {$name} has no value here"))
                i = end + 1
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }
}

/** The values a prompt template is filled with, from a target's last full run in [history]. */
object PromptValues {
    /** What `{tests}` reads when discovery found no related test; prompt templates key off this exact text. */
    const val NO_TESTS = "No related tests found"

    private val UNDETECTED =setOf(MutantStatus.Survived, MutantStatus.NoCoverage)

    fun of(target: String, tests: List<String>, history: HistoryStore, workspaceRoot: Path): Map<String, String> {
        val last = history.lastFor(target)
        val report = last?.let(history::report)
        val survivors = report?.mutants.orEmpty().filter { it.mutant.status in UNDETECTED }.map {
            "- ${it.file}:${it.mutant.location.start.line} ${it.mutant.mutatorName} -> ${it.mutant.replacement.orEmpty()}"
        }
        val lastRun = when {
            last == null -> "no run"
            else -> {
                val score = Metrics.of(report?.mutants.orEmpty().map { it.mutant.status }).mutationScore
                val label = if (last.sampled) ", sampled (${last.sampleSize ?: "?"} mutants)" else ""
                "${last.runId}: " + (score?.let { "%.2f%%".format(java.util.Locale.ROOT, it) } ?: "no score") + label
            }
        }
        return mapOf(
            "target" to target,
            "tests" to if (tests.isEmpty()) NO_TESTS else tests.joinToString("\n") { "- $it" },
            "survivors" to survivors.joinToString("\n"),
            "lastRun" to lastRun,
            "workspaceRoot" to workspaceRoot.toString(),
        )
    }
}

