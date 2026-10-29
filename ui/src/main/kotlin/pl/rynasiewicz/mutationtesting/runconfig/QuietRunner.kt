package pl.rynasiewicz.mutationtesting.runconfig

import pl.rynasiewicz.mutationtesting.controller.AdapterEvent
import pl.rynasiewicz.mutationtesting.controller.EditorLock
import pl.rynasiewicz.mutationtesting.controller.RunObserver
import java.nio.file.Path

/** `listTargets` outside a run touches no file, so nothing is locked. */
internal object NoLock : EditorLock {
    override fun lock(files: List<Path>) = Unit
    override fun unlock(files: List<Path>) = Unit
}

/** `listTargets` outside a run has no console to write to. */
internal object Silent : RunObserver {
    override fun event(event: AdapterEvent) = Unit
    override fun output(line: String) = Unit
    override fun warning(message: String) = Unit
}
