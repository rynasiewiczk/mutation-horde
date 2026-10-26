package pl.rynasiewicz.mutationtesting.run

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.KillableColoredProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.ConsoleViewContentType
import java.nio.charset.StandardCharsets

/** Starts a [BashCommand] and streams its output, ANSI colours included, into [console]. */
class ConsoleLauncher(private val console: ConsoleView) : Launcher {
    override fun start(command: BashCommand, listener: RunListener): RunningProcess {
        console.print("$ ${command.script}\n", ConsoleViewContentType.SYSTEM_OUTPUT)
        val line = GeneralCommandLine(listOf(command.exe) + command.args)
            .withWorkingDirectory(command.workDir)
            .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
            .withCharset(StandardCharsets.UTF_8)
        val handler = KillableColoredProcessHandler(line)
        console.attachToProcess(handler)
        handler.addProcessListener(object : ProcessListener {
            override fun processTerminated(event: ProcessEvent) {
                console.print("\nExited with code ${event.exitCode}\n", ConsoleViewContentType.SYSTEM_OUTPUT)
                listener.finished(event.exitCode)
            }
        })
        handler.startNotify()
        // On Windows killing bash leaves dart_mutant and flutter test running, so walk the tree.
        return RunningProcess { killTree(JavaProcNode(handler.process.toHandle())) }
    }
}
