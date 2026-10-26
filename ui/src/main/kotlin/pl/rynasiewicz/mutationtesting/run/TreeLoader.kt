package pl.rynasiewicz.mutationtesting.run

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import pl.rynasiewicz.mutationtesting.model.TreeLoad
import pl.rynasiewicz.mutationtesting.model.parseTree
import java.nio.charset.StandardCharsets

private const val LOAD_TIMEOUT_MS = 120_000

/** Runs tree.dart and maps its output; blocks, so call it off the EDT. */
fun loadTree(command: BashCommand): TreeLoad {
    val line = GeneralCommandLine(listOf(command.exe) + command.args)
        .withWorkingDirectory(command.workDir)
        .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
        .withCharset(StandardCharsets.UTF_8)
    val output = try {
        CapturingProcessHandler(line).runProcess(LOAD_TIMEOUT_MS)
    } catch (e: Exception) {
        return TreeLoad.Failed("Could not start Git Bash: ${e.message}")
    }
    return when {
        output.isTimeout -> TreeLoad.Failed("tree.dart timed out")
        output.exitCode != 0 -> TreeLoad.Failed("tree.dart exited with ${output.exitCode}: ${output.stderr.trim()}")
        else -> parseTree(output.stdout)
    }
}
