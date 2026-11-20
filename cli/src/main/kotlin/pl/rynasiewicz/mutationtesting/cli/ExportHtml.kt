package pl.rynasiewicz.mutationtesting.cli

import pl.rynasiewicz.mutationtesting.config.ConfigLoader
import pl.rynasiewicz.mutationtesting.history.HistoryStore
import pl.rynasiewicz.mutationtesting.report.HtmlExport
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path

internal const val EXPORT_USAGE = "usage: mutation-controller export-html <run-id> --workspace <name> [--out <file>]"

/** `export-html <run> --workspace <name> [--out <file>]`: one self-contained HTML page for a stored run. Returns the exit code. */
class ExportHtml(private val projectRoot: Path, private val out: PrintStream, private val err: PrintStream) {
    private class Parsed(val run: String, val workspace: String, val out: Path?)

    fun run(args: List<String>): Int {
        val parsed = try {
            parse(args)
        } catch (e: IllegalArgumentException) {
            return usage(e.message.orEmpty())
        }
        val load = ConfigLoader.load(projectRoot, emptyList())
        val config = load.config ?: return usage(load.errors.joinToString("\n") { "${it.pointer}: ${it.message}".trim(' ', ':') })
        val workspace = config.workspaces.orEmpty().firstOrNull { it.name == parsed.workspace }
            ?: return usage("unknown workspace '${parsed.workspace}'; the config has: ${config.workspaces.orEmpty().joinToString { it.name.orEmpty() }}")
        val root = projectRoot.resolve(workspace.root.orEmpty()).toAbsolutePath().normalize()
        val storage = workspace.storage
        val reports = root.resolve(storage?.reports ?: return usage("workspace '${parsed.workspace}' declares no storage.reports"))
        val history = HistoryStore(reports, workspace.name.orEmpty(), storage)
        val entry = history.load().entries.firstOrNull { it.runId == parsed.run }
            ?: return usage("no stored run '${parsed.run}' in workspace '${parsed.workspace}'")
        val html = try {
            HtmlExport.render(history.report(entry), "Mutation report ${entry.runId}")
        } catch (e: Exception) {
            err.println("error: run '${entry.runId}' has no readable report: ${e.message}")
            return EXIT_CRASH
        }
        val target = (parsed.out ?: Path.of("${entry.runId}.html")).toAbsolutePath()
        target.parent?.let(Files::createDirectories)
        Files.writeString(target, html)
        out.println("wrote $target")
        return 0
    }

    private fun parse(args: List<String>): Parsed {
        var run: String? = null
        var workspace: String? = null
        var outFile: String? = null
        var i = 0
        while (i < args.size) {
            when (val arg = args[i]) {
                "--workspace", "--out" -> {
                    require(i + 1 < args.size) { "$arg needs a value" }
                    if (arg == "--out") outFile = args[++i] else workspace = args[++i]
                }
                else -> {
                    require(!arg.startsWith("-")) { "unknown option: $arg" }
                    require(run == null) { "only one run id may be given" }
                    run = arg
                }
            }
            i++
        }
        return Parsed(requireNotNull(run) { "export-html needs a run id" }, requireNotNull(workspace) { "--workspace is required" }, outFile?.let(Path::of))
    }

    private fun usage(message: String): Int {
        err.println("error: $message")
        err.println(EXPORT_USAGE)
        return EXIT_USAGE
    }

    private companion object {
        const val EXIT_CRASH = 1
    }
}
