package pl.rynasiewicz.mutationtesting.adapters

import pl.rynasiewicz.mutationtesting.contract.ContractGate
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Capability
import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.config.EventChannel
import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.config.Variables
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.config.forOs
import pl.rynasiewicz.mutationtesting.protocol.AdapterDriver
import pl.rynasiewicz.mutationtesting.protocol.AdapterRun
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** Loads an adapter's committed config from [projectRoot] and runs its commands as plain processes. */
class ConfigDriver(
    projectRoot: Path,
    private val target: String,
    private val scratch: Path,
    extraVariables: Map<String, String> = emptyMap(),
    workspaceName: String? = null,
) : AdapterDriver {
    val workspace: Workspace
    private val adapter: Adapter

    init {
        val result = ConfigLoader.load(projectRoot, emptyList())
        check(result.errors.isEmpty()) { result.errors.toString() }
        val workspaces = result.config!!.workspaces!!
        workspace = if (workspaceName == null) workspaces.single() else workspaces.single { it.name == workspaceName }
        adapter = workspace.adapter!!.forOs(Os.current())
    }

    override val capabilities: Set<Capability> = adapter.capabilities.orEmpty().toSet()
    override val mutatesInPlace = adapter.mutatesInPlace == true
    override val workspaceRoot: Path = projectRoot.resolve(workspace.root!!).toAbsolutePath().normalize()
    /** A file target is what a `mutatesInPlace` adapter may rewrite; a folder or no target snapshots nothing. */
    override val targetFiles: List<Path>
        get() = listOf(workspaceRoot.resolve(target)).filter { target.isNotEmpty() && Files.isRegularFile(it) }

    private val eventsFile = scratch.resolve("events.ndjson")

    /** Every line any command printed, for assertions on the output pane's content. */
    val output = mutableListOf<String>()

    private val variables = Variables(
        mapOf(
            "workspaceRoot" to workspaceRoot.toString(),
            "target" to target,
            "eventsFile" to eventsFile.toString(),
            "reportPath" to scratch.resolve("report.json").toString(),
        ) + extraVariables,
        System::getenv,
    )

    private fun exec(argv: List<String>): Int {
        val process = ProcessBuilder(variables.expandArgv(argv)).directory(workspaceRoot.toFile()).redirectErrorStream(true).start()
        output += process.inputStream.bufferedReader().readLines()
        check(process.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES)) { "$argv did not finish" }
        return process.exitValue()
    }

    override fun prepare() = adapter.prepare?.let(::exec)
    override fun listTargets(): String? = null

    /** stdout only: `dart run` prints build-hook progress on stderr, which is not part of the document. */
    override fun describe(): String? = adapter.describe?.let { argv ->
        val process = ProcessBuilder(variables.expandArgv(argv)).directory(workspaceRoot.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val out = process.inputStream.bufferedReader().readText()
        check(process.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES)) { "$argv did not finish" }
        check(process.exitValue() == 0) { "$argv exited with ${process.exitValue()}" }
        ContractGate.checkDescribe(out)
        out
    }
    override fun cleanup() = adapter.cleanup?.let(::exec)

    override fun run(): AdapterRun {
        check(adapter.events == EventChannel.FILE)
        Files.deleteIfExists(eventsFile)
        val code = exec(adapter.run!!)
        return AdapterRun(if (Files.exists(eventsFile)) Files.readAllLines(eventsFile) else emptyList(), code)
    }

    private companion object {
        const val TIMEOUT_MINUTES = 15L
    }
}
