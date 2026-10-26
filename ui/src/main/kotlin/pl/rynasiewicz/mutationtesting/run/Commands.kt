package pl.rynasiewicz.mutationtesting.run

import pl.rynasiewicz.mutationtesting.settings.AppSettingsState
import pl.rynasiewicz.mutationtesting.settings.ResolvedPaths
import pl.rynasiewicz.mutationtesting.update.PLUGIN_DIR
import java.nio.file.Path

/** A Git Bash invocation: `exe -c script`, run in [workDir]. */
data class BashCommand(val exe: String, val script: String, val workDir: Path) {
    val args get() = listOf("-c", script)
}

/** Builds the tree load, mutation run, plain test run and plugin build commands from the settings. */
class Commands(
    private val app: AppSettingsState,
    private val paths: ResolvedPaths,
    private val timeoutSecs: Int,
) {
    private val outputs = "--history ${quote(bashPath(paths.historyFile))} --reports-dir ${quote(bashPath(paths.reportsDir))}"

    fun treeLoad() = bash("dart run tool/mutation/tree.dart $outputs")

    fun mutationRun(folder: String, recursive: Boolean, sample: Int?, tests: List<String>): BashCommand {
        require(tests.isNotEmpty()) { "a mutation run needs at least one test" }
        val parts = buildList {
            add(quote(bashPath(paths.runScript)))
            add("path")
            add(quote(folder))
            if (!recursive) add("--no-recursive")
            add("--tests ${quote(tests.joinToString(";"))}")
            add(outputs)
            add("--timeout $timeoutSecs")
            if (sample != null) add("-- --sample $sample")
        }
        return bash(dartMutantPathPrefix() + parts.joinToString(" "))
    }

    /** With [report], flutter also writes its JSON reporter output there for [parseTestReport]. */
    fun testRun(tests: List<String>, report: Path? = null): BashCommand {
        val reporter = report?.let { "--file-reporter " + quote("json:" + it.toString().replace('\\', '/')) + " " }.orEmpty()
        return bash("flutter test " + reporter + tests.joinToString(" ") { quote(it) })
    }

    /** Builds this plugin's zip into its build/distributions folder. */
    fun pluginBuild() = BashCommand(app.gitBashPath, "./gradlew buildPlugin", paths.appRoot.resolve(PLUGIN_DIR))

    /** run.sh calls `dart_mutant` by name, so a configured path contributes its folder to PATH. */
    private fun dartMutantPathPrefix(): String {
        val dir = Path.of(app.dartMutantPath).parent ?: return ""
        return "PATH=${quote(bashPath(dir))}:\"\$PATH\" "
    }

    private fun bash(script: String) = BashCommand(app.gitBashPath, script, paths.appRoot)
}

/** `C:\a\b` becomes `/c/a/b`, the form Git Bash accepts inside PATH and scripts. */
fun bashPath(path: Path): String {
    val s = path.toString().replace('\\', '/')
    val drive = Regex("^([A-Za-z]):/").find(s) ?: return s
    return "/" + drive.groupValues[1].lowercase() + "/" + s.substring(drive.range.last + 1)
}

/** Single-quotes [s] for bash. */
fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
