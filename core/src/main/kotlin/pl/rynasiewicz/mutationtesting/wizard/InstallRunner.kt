package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.controller.JavaProcNode
import pl.rynasiewicz.mutationtesting.controller.killTree
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Runs one prerequisite's install command for the wizard's Run action. */
fun interface InstallRunner {
    sealed interface Outcome {
        data class Exited(val exitCode: Int, val stderr: List<String>) : Outcome
        data object TimedOut : Outcome
    }

    fun run(argv: List<String>, cwd: Path, timeout: Duration): Outcome

    companion object {
        /** A real process with stdin closed; on timeout [kill] stops it, by default its whole tree. */
        fun process(kill: (Process) -> Unit = { killTree(JavaProcNode(it.toHandle())) }): InstallRunner = InstallRunner { argv, cwd, timeout ->
            val process = ProcessBuilder(argv).directory(cwd.toFile()).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            process.outputStream.close()
            val stderr = StringBuffer()
            val reader = thread(isDaemon = true) { runCatching { process.errorStream.reader().use { stderr.append(it.readText()) } } }
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                kill(process)
                return@InstallRunner Outcome.TimedOut
            }
            reader.join(READER_GRACE_MILLIS)
            Outcome.Exited(process.exitValue(), stderr.lines().filter { it.isNotEmpty() })
        }

        /** How long the stderr reader may run on after exit; a leftover child can hold the pipe. */
        private const val READER_GRACE_MILLIS = 5_000L
    }
}
