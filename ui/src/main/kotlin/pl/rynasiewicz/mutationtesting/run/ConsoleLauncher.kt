package pl.rynasiewicz.mutationtesting.run

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.KillableColoredProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.util.Key
import pl.rynasiewicz.mutationtesting.controller.JavaProcNode
import pl.rynasiewicz.mutationtesting.controller.killTree
import java.nio.charset.StandardCharsets

/**
 * Starts a [BashCommand] and streams its output, ANSI colours included, into [console], line by line
 * so the tools' banners ([isToolNoise]) can be dropped.
 */
class ConsoleLauncher(
    private val console: ConsoleView,
    private val onProgress: (MutantProgress) -> Unit = {},
) : Launcher {
    override fun start(command: BashCommand, listener: RunListener): RunningProcess {
        console.print("$ ${command.script}\n", ConsoleViewContentType.SYSTEM_OUTPUT)
        val line = GeneralCommandLine(listOf(command.exe) + command.args)
            .withWorkingDirectory(command.workDir)
            .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
            .withCharset(StandardCharsets.UTF_8)
        val handler = KillableColoredProcessHandler(line)
        // The current output line's coloured chunks, held until its newline decides whether it is noise.
        val pending = mutableListOf<Pair<String, Key<*>>>()
        fun flush() {
            val text = pending.joinToString("") { it.first }
            parseMutantProgress(text.replace(Regex("\u001B\\[[0-9;]*m"), ""))?.let(onProgress)
            if (!isToolNoise(text)) {
                pending.forEach { (text, type) -> console.print(text, ConsoleViewContentType.getConsoleViewType(type)) }
            }
            pending.clear()
        }
        handler.addProcessListener(object : ProcessListener {
            // stdout and stderr arrive on separate reader threads.
            override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) = synchronized(pending) {
                var text = event.text
                while (true) {
                    val end = text.indexOf('\n')
                    if (end < 0) break
                    pending += text.substring(0, end + 1) to outputType
                    flush()
                    text = text.substring(end + 1)
                }
                if (text.isNotEmpty()) pending += text to outputType
            }

            override fun processTerminated(event: ProcessEvent) {
                synchronized(pending) { flush() }
                console.print("\nExited with code ${event.exitCode}\n", ConsoleViewContentType.SYSTEM_OUTPUT)
                listener.finished(event.exitCode)
            }
        })
        handler.startNotify()
        // On Windows killing bash leaves dart_mutant and flutter test running, so walk the tree.
        return RunningProcess { killTree(JavaProcNode(handler.process.toHandle())) }
    }
}
