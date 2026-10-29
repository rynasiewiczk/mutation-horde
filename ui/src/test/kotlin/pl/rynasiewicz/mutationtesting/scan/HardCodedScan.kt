package pl.rynasiewicz.mutationtesting.scan

import java.nio.file.Files
import java.nio.file.Path

enum class Kind { PATH, COMMAND, REGEX, TEMPLATE, NUMBER }

data class Violation(val file: String, val line: Int, val kind: Kind, val literal: String)

/**
 * Finds values in controller sources that belong in configuration: string literals that look like a
 * path, a command name, a regex or a prompt template, and numeric literals other than 0 and 1.
 * Comments are skipped. It reads text, not a syntax tree, so it errs towards reporting.
 */
object HardCodedScan {
    private val STRING = Regex("\"\"\"[\\s\\S]*?\"\"\"|\"(?:[^\"\\\\\\n]|\\\\.)*\"")
    private val NUMBER = Regex("(?<![\\w.])\\d+(?:\\.\\d+)?[LlFf]?(?![\\w.])")
    private val PATH_LIKE = Regex("[/\\\\][^\\s\"]*\\.[A-Za-z][A-Za-z0-9]{0,4}\\b|\\blib\\b|\\btest\\b|\\.dart\\b|_test\\b")
    private val COMMAND = Regex("\\b(dart|flutter|bash|gradle|gradlew)\\b|run\\.sh")
    private val REGEX_SHAPE = Regex("\\\\\\\\[sdwbSDWB]|\\.\\*|\\^\\\\|\\[\\^|\\(\\?[:=!<]|\\$\"\\s*\\)?\\s*\\.toRegex")
    private val REGEX_CALL = Regex("(Regex|Pattern\\.compile)\\(\\s*$")
    private val TEMPLATE = Regex("(?<!\\$)\\{(target|tests|survivors|lastRun|workspaceRoot)}")

    fun scan(name: String, text: String): List<Violation> {
        val code = stripComments(text)
        val violations = mutableListOf<Violation>()
        val strings = STRING.findAll(code).toList()
        for (match in strings) {
            val literal = match.value
            val line = lineOf(code, match.range.first)
            val before = code.substring(0, match.range.first)
            val after = code.substring(match.range.last + 1).take(TO_REGEX.length)
            val kinds = buildList {
                if (PATH_LIKE.containsMatchIn(literal)) add(Kind.PATH)
                if (COMMAND.containsMatchIn(literal)) add(Kind.COMMAND)
                if (REGEX_SHAPE.containsMatchIn(literal) || REGEX_CALL.containsMatchIn(before) || after == TO_REGEX) add(Kind.REGEX)
                if (TEMPLATE.containsMatchIn(literal)) add(Kind.TEMPLATE)
            }
            kinds.forEach { violations += Violation(name, line, it, literal) }
        }
        // Numbers inside string literals are text, not values.
        val masked = strings.fold(StringBuilder(code)) { sb, m -> m.range.forEach { if (sb[it] != '\n') sb.setCharAt(it, ' ') }; sb }.toString()
        NUMBER.findAll(masked).filter { it.value.trimEnd('L', 'l', 'F', 'f') !in ALLOWED_NUMBERS }.forEach {
            violations += Violation(name, lineOf(masked, it.range.first), Kind.NUMBER, it.value)
        }
        return violations
    }

    fun scanTree(root: Path, packages: List<String>): List<Violation> = packages.flatMap { pkg ->
        val dir = root.resolve(pkg)
        if (!Files.isDirectory(dir)) return@flatMap emptyList()
        Files.walk(dir).use { files -> files.filter { it.toString().endsWith(KOTLIN) }.toList() }
            .flatMap { scan(root.relativize(it).joinToString("/"), Files.readString(it)) }
    }

    /** Blanks comments, keeping line breaks so line numbers still match. */
    private fun stripComments(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        var inString = false
        while (i < text.length) {
            val c = text[i]
            when {
                inString -> {
                    out.append(c)
                    if (c == '\\' && i + 1 < text.length) out.append(text[++i]) else if (c == '"') inString = false
                    i++
                }
                c == '"' -> { inString = true; out.append(c); i++ }
                text.startsWith("//", i) -> while (i < text.length && text[i] != '\n') { out.append(' '); i++ }
                text.startsWith("/*", i) -> {
                    val end = text.indexOf("*/", i + 2).let { if (it < 0) text.length else it + 2 }
                    while (i < end) { out.append(if (text[i] == '\n') '\n' else ' '); i++ }
                }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }

    private fun lineOf(text: String, offset: Int) = text.substring(0, offset).count { it == '\n' } + 1

    private val ALLOWED_NUMBERS = setOf("0", "1", "0.0", "1.0")
    private const val TO_REGEX = ".toRegex"
    private const val KOTLIN = ".kt"
}
