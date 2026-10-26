package pl.rynasiewicz.mutationtesting.run

private val BOX_EDGES = setOf('┌', '│', '└', '╔', '║', '╚')

/** A line of a boxed flutter/dart tool banner (update available, welcome), not run output. */
fun isToolNoise(line: String): Boolean = line.trimStart().firstOrNull() in BOX_EDGES
