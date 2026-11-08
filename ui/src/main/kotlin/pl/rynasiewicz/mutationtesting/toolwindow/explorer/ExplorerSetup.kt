package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import java.nio.file.Files
import java.nio.file.Path

/** Whether the Explorer's empty state links the setup wizard. */
object ExplorerSetup {
    const val EMPTY_TEXT = "No mutation testing configuration"
    const val LINK_TEXT = "Set Up Mutation Testing..."

    /** Only without the committed file: a local file alone configures nothing. */
    fun offersSetup(projectRoot: Path): Boolean = !Files.isRegularFile(projectRoot.resolve(ConfigFiles.COMMITTED))
}
