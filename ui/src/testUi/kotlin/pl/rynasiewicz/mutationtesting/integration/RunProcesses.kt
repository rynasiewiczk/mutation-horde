package pl.rynasiewicz.mutationtesting.integration

import com.intellij.driver.client.Driver
import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.client.Remote
import com.intellij.driver.client.service
import com.intellij.driver.sdk.singleProject
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.ui
import kotlin.time.Duration.Companion.seconds
import java.nio.file.Files
import java.nio.file.Path

/**
 * The adapter process of a run on [project], found by its command line (`--events-file <path>` and the project directory),
 * because the IDE under test is a separate process and the test JVM has no handle to its children.
 */
class AdapterProcess(private val project: Path) {
    private val flag = Regex("""--events-file\s+(?:"([^"]+)"|(.+?))(?=\s+--|\s*$)""")

    /** Pid and command line of every adapter process of this project. Windows hides other processes' command lines from the JDK, so it asks CIM. */
    private fun candidates(): List<Pair<Long, String>> {
        val own = project.fileName.toString()
        val all = if (System.getProperty("os.name").startsWith("Windows")) windowsCommandLines() else
            ProcessHandle.allProcesses().map { it.pid() to it.info().commandLine().orElse("") }.toList()
        return all.filter { (_, line) -> "--events-file" in line && own in line }
    }

    private fun windowsCommandLines(filter: String = "CommandLine like '%--events-file%'"): List<Pair<Long, String>> {
        val out = powershell("Get-CimInstance Win32_Process -Filter \"$filter\" | ForEach-Object { \"\$(\$_.ProcessId)`t\$(\$_.CommandLine)\" }")
        return out.lines().mapNotNull { l -> l.split('\t', limit = 2).takeIf { it.size == 2 && it[0].trim().toLongOrNull() != null }?.let { it[0].trim().toLong() to it[1] } }
    }

    /** Runs [script] with an encoded command: no argument quoting for Windows to mangle. */
    private fun powershell(script: String): String {
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
        val process = ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().readText()
        process.waitFor()
        return out
    }

    /** What the process lookup sees, for a failure message. */
    fun debug(): String =
        "candidates=${candidates()} eventsFile=${eventsFile()} nodes=${windowsCommandLines("Name like 'node%'").map { it.first to it.second.take(300) }}"

    /** The events file of the running adapter, or null while no adapter runs. */
    fun eventsFile(): Path? = candidates().firstNotNullOfOrNull { (_, line) ->
        flag.find(line)?.let { m -> Path.of(m.groupValues[1].ifEmpty { m.groupValues[2] }) }
    }

    /** Whether the events file holds at least one tested-mutant event (StrykerJS sends no per-mutant start event). */
    fun hasMutantResult(): Boolean {
        val file = eventsFile() ?: return false
        return Files.isRegularFile(file) && Files.readAllLines(file).any { "\"mutantTested\"" in it }
    }

    /** Pids of the adapter and everything below it, at this moment. */
    fun tree(): Set<Long> = candidates().flatMap { (pid, _) -> listOf(pid) + (ProcessHandle.of(pid).map { h -> h.descendants().map { it.pid() }.toList() }.orElse(emptyList())) }.toSet()
}

@Remote("com.intellij.openapi.actionSystem.impl.ActionButton")
interface ActionButtonInfoRef {
    fun getAction(): ActionInfoRef
}

@Remote("com.intellij.openapi.actionSystem.AnAction")
interface ActionInfoRef {
    fun getTemplateText(): String?
}

@Remote("com.intellij.execution.ExecutionManager")
interface ExecutionManagerRef {
    fun getRunningProcesses(): Array<ProcessHandlerRef>
}

@Remote("com.intellij.execution.process.ProcessHandler")
interface ProcessHandlerRef {
    fun destroyProcess()
    fun isProcessTerminated(): Boolean
}

/** The Run tool window's own controls. */
object RunConsole {
    private val SUMMARY = Regex("""\d+ tests? (?:failed|passed)(?:, \d+ passed)?(?:, \d+ ignored)?""")

    /** Template text of every toolbar button's action in the IDE window, to find a button whose accessible name is unset. */
    fun buttons(driver: Driver): List<Pair<UiComponent, String>> =
        driver.ui.xx("//div[@class='ActionButton']").list().map { it to runCatching { driver.cast(it.component, ActionButtonInfoRef::class).getAction().getTemplateText().orEmpty() }.getOrDefault("") }

    /** Clicks the Run window's Rerun Failed Tests toolbar button. */
    fun rerunFailed(driver: Driver) {
        fun button() = buttons(driver).firstOrNull { it.second.contains("Rerun Failed") }?.first
        IdeScenario.eventually("the Run window's Rerun Failed Tests button", describe = { "buttons: ${buttons(driver).map { it.second }}" }) { button() != null }
        val target = button()!!
        driver.withContext(OnDispatcher.EDT) { driver.cast(target.component, ActionButtonRef::class).click() }
    }

    /** The result line the Run window shows for the last run (for example "1 test failed"), or null while there is none. */
    fun summary(driver: Driver): String? =
        driver.ui.xx("//div[@class='IdeFrameImpl']").list().flatMap { f -> f.getAllTexts().map { it.text } }.firstNotNullOfOrNull { SUMMARY.find(it)?.value }

    /**
     * Whether a run of the project is still going: a mutation run's process ends only after the controller stored its
     * result, so this, not the Run window's summary, says the result is on disk.
     */
    fun running(driver: Driver): Boolean {
        val manager = driver.service(ExecutionManagerRef::class, driver.singleProject())
        return driver.withContext(OnDispatcher.EDT) { manager.getRunningProcesses().any { !it.isProcessTerminated() } }
    }

    /**
     * Does what the Run window's Stop button does: destroys the running process handlers of the project. The button's
     * action is disabled without the Run content as its context, which a driver call cannot supply.
     */
    fun stop(driver: Driver) {
        val manager = driver.service(ExecutionManagerRef::class, driver.singleProject())
        driver.withContext(OnDispatcher.EDT) { manager.getRunningProcesses().forEach { it.destroyProcess() } }
    }
}
