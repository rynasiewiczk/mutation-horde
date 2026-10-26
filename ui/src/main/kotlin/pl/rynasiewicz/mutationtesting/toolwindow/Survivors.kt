package pl.rynasiewicz.mutationtesting.toolwindow

import pl.rynasiewicz.mutationtesting.model.Survivor
import java.nio.file.Path

data class SurvivorGroup(val file: String, val survivors: List<Survivor>)

/** Survivors per file, files by path, survivors by line then column. */
fun groupSurvivors(survivors: List<Survivor>): List<SurvivorGroup> =
    survivors.groupBy { it.file }.toSortedMap().map { (file, list) ->
        SurvivorGroup(file, list.sortedWith(compareBy({ it.line }, { it.column })))
    }

/** Survivor files are relative to the app root (tree.dart writes `lib/...`). */
fun survivorPath(appRoot: Path, file: String): Path = appRoot.resolve(file).normalize()

/** Report positions are 1-based; OpenFileDescriptor's are 0-based. */
fun editorPosition(s: Survivor): Pair<Int, Int> = (s.line - 1).coerceAtLeast(0) to (s.column - 1).coerceAtLeast(0)

fun survivorLabel(s: Survivor) = "${s.line}:${s.column}  ${s.mutator} -> ${s.replacement}"

/** Full text for the details pane, like Rider's test output for the selected node. */
fun survivorDetails(s: Survivor) = """
    |${s.file}:${s.line}:${s.column}
    |
    |Mutator:     ${s.mutator}
    |Replacement: ${s.replacement}
    |
    |${s.description}
""".trimMargin()

fun groupDetails(g: SurvivorGroup) = "${g.file}: ${g.survivors.size} survivor(s)\n\n" +
    g.survivors.joinToString("\n\n") { survivorDetails(it) }

/**
 * The tests likely to cover [s]: related tests named after its file (`lib/a/b.dart` -> `.../b_test.dart`),
 * or every related test when none is.
 */
fun survivorTests(s: Survivor, related: List<String>): List<String> {
    val name = s.file.substringAfterLast('/').removeSuffix(".dart") + "_test.dart"
    return related.filter { it.substringAfterLast('/') == name }.ifEmpty { related }
}

/** A Claude prompt asking to investigate why the tests let [s] survive. */
fun survivorPrompt(s: Survivor, tests: List<String>, sourceLine: String?) = buildString {
    appendLine("A mutation-testing run (dart_mutant) found a surviving mutant: the tests still pass with this change applied.")
    appendLine()
    appendLine("Location:    ${s.file}:${s.line}:${s.column}")
    sourceLine?.let { appendLine("Source line: ${it.trim()}") }
    appendLine("Mutator:     ${s.mutator}")
    appendLine("Replacement: ${s.replacement}")
    appendLine("Description: ${s.description}")
    appendLine()
    appendLine("Related tests:")
    if (tests.isEmpty()) appendLine("- (none found)") else tests.forEach { appendLine("- $it") }
    appendLine()
    appendLine("Investigate why no test kills this mutant. Read the code at the location and the related tests, then decide:")
    appendLine("1. If the mutation changes observable behaviour, add or strengthen a test that fails with the mutant and passes without it.")
    appendLine("2. If it is equivalent (no observable difference), explain why, and say whether the code can be simplified.")
    append("Don't change production behaviour just to kill the mutant.")
}

private val TEST_START = Regex("""^\s*(test|testWidgets)\s*\(""")
private val IDENTIFIER = Regex("""[A-Za-z_]\w{2,}""")
private val DART_KEYWORDS = setOf(
    "final", "const", "var", "return", "if", "else", "for", "while", "true", "false", "null", "this",
    "await", "async", "new", "void", "int", "double", "bool", "String", "List", "Map",
)

/**
 * The 0-based line to open a test file at for a survivor whose source line is [sourceLine]: the
 * `test(`/`testWidgets(` whose body names the most identifiers from it, else the first test, else the top.
 * A report doesn't say which test covers a mutant, so this is a best guess.
 */
fun testLineFor(sourceLine: String?, testLines: List<String>): Int {
    val starts = testLines.indices.filter { TEST_START.containsMatchIn(testLines[it]) }
    if (starts.isEmpty()) return 0
    val names = IDENTIFIER.findAll(sourceLine.orEmpty()).map { it.value }.filterNot { it in DART_KEYWORDS }.toSet()
    val score = { i: Int ->
        val end = starts.firstOrNull { it > starts[i] } ?: testLines.size
        val words = testLines.subList(starts[i], end).flatMap { line -> IDENTIFIER.findAll(line).map { it.value } }.toSet()
        names.count { it in words }
    }
    // maxBy keeps the first of equal scores, so a tie (or no match) picks the earliest test.
    return starts[starts.indices.maxBy(score)]
}
