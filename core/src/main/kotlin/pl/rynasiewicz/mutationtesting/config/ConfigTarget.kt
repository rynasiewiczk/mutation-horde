package pl.rynasiewicz.mutationtesting.config

import java.nio.file.Path

/** Where "Open config" lands. */
object ConfigTarget {
    /**
     * The located error with the lowest line (the file's first problem, whatever order the loader reported them in), else the
     * top of the committed file.
     */
    fun of(projectRoot: Path, loadErrors: List<LocatedError>): FileLocation =
        loadErrors.mapNotNull { it.location }.minWithOrNull(compareBy({ it.line }, { it.column }))
            ?: FileLocation(projectRoot.resolve(ConfigFiles.COMMITTED), 1, 1)
}
