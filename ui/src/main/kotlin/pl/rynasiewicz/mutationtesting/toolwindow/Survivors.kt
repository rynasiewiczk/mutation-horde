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
