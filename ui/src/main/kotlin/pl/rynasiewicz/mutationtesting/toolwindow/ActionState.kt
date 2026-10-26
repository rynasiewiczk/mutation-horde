package pl.rynasiewicz.mutationtesting.toolwindow

enum class RunAction { MUTATION_RUN, TEST_RUN, CANCEL }

sealed interface Selection {
    data object None : Selection
    data object TestFile : Selection
    data class Folder(val tickedTests: Int) : Selection
}

/** One run at a time: while one runs, only Cancel is available. */
fun enabledActions(selection: Selection, running: Boolean): Set<RunAction> = when {
    running -> setOf(RunAction.CANCEL)
    selection is Selection.TestFile -> setOf(RunAction.TEST_RUN)
    selection is Selection.Folder && selection.tickedTests > 0 -> setOf(RunAction.MUTATION_RUN, RunAction.TEST_RUN)
    else -> emptySet()
}

/** The sample field, already validated by validateSample: blank means no sampling. */
fun parseSample(text: String): Int? = text.trim().takeIf { it.isNotEmpty() }?.toInt()

/** A folder's own checkbox: ticked only when every child is; an empty folder counts as ticked. */
fun folderChecked(children: List<Boolean>): Boolean = children.all { it }

/** The clickable text drawn after a tree node's name. */
fun inlineButtonLabel(action: RunAction): String = when (action) {
    RunAction.MUTATION_RUN -> "\u25B6 Mutate"
    RunAction.TEST_RUN -> "\u25B6 Test"
    RunAction.CANCEL -> "Cancel"
}
