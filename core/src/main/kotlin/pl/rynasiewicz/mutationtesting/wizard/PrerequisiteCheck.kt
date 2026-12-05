package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.config.Os
import pl.rynasiewicz.mutationtesting.controller.JavaProcNode
import pl.rynasiewicz.mutationtesting.controller.killTree
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Runs a tool's version command in [dir] (the workspace root); the only process a prerequisite check starts. */
fun interface VersionProbe {
    sealed interface Output {
        data class Exited(val exitCode: Int, val stdout: String, val stderr: String) : Output
        data object TimedOut : Output
        data object NotStarted : Output
    }

    fun run(argv: List<String>, timeout: Duration, dir: Path?): Output

    companion object {
        /** How long readers may run on after exit; a leftover child (`flutter.bat`'s) can hold the pipe. */
        private val READER_GRACE: Duration = Duration.ofSeconds(5)

        /** A real process with stdin closed; on timeout its whole tree is killed. */
        fun process(): VersionProbe = VersionProbe { argv, timeout, dir ->
            val process = try {
                ProcessBuilder(argv).apply { dir?.let { directory(it.toFile()) } }.start()
            } catch (_: IOException) {
                return@VersionProbe Output.NotStarted
            }
            process.outputStream.close()
            val stdout = StringBuffer()
            val stderr = StringBuffer()
            val readers = listOf(process.inputStream to stdout, process.errorStream to stderr).map { (stream, sink) ->
                // Appended as it arrives, so what was printed is kept even when the pipe never closes.
                thread(isDaemon = true) {
                    runCatching {
                        stream.reader().use { r ->
                            val buffer = CharArray(BUFFER)
                            while (true) {
                                val n = r.read(buffer)
                                if (n < 0) break
                                sink.append(buffer, 0, n)
                            }
                        }
                    }
                }
            }
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                killTree(JavaProcNode(process.toHandle()))
                return@VersionProbe Output.TimedOut
            }
            readers.forEach { it.join(READER_GRACE.toMillis()) }
            Output.Exited(process.exitValue(), stdout.toString(), stderr.toString())
        }

        private const val BUFFER = 4096
    }
}

/**
 * Checks a descriptor's prerequisites for one workspace and reports each with its hint. It only reads
 * files and runs the descriptor's version commands; it never installs or fixes anything.
 */
object PrerequisiteCheck {
    /** WILL_RUN_IN_SETUP: missing, but a `verifySetup` command creates it and setup has not run yet. */
    enum class Status {
        OK, MISSING, TOO_OLD, WILL_RUN_IN_SETUP,

        /** Outside a supported range whose descriptor sets `refuseOutsideMajor`: flagged in the guide; refusing the run is not implemented yet. */
        UNSUPPORTED,
    }

    /** [found] is the detected version; [detail] says why a check failed; [hint] has its variables expanded. */
    data class Result(
        val prerequisite: Prerequisite,
        val status: Status,
        val hint: String,
        val found: String? = null,
        val detail: String? = null,
        /** Set when [found] is outside the supported range: it only warns, the status stays OK. */
        val warning: String? = null,
    )

    val DEFAULT_TIMEOUT: Duration = Duration.ofSeconds(15)

    fun check(
        descriptor: AdapterDescriptor,
        workspaceRoot: Path,
        os: Os = Os.current(),
        probe: VersionProbe = VersionProbe.process(),
        timeout: Duration = DEFAULT_TIMEOUT,
        beforeSetup: Boolean = false,
    ): List<Result> {
        val template = DescriptorTemplate(descriptor, workspaceRoot)
        fun expand(text: String) = template.text(text)
        return descriptor.prerequisites.map { p ->
            val hint = expand(p.hint)
            val result = when (p) {
                is Prerequisite.Tool -> tool(p, hint, os, probe, p.timeout ?: timeout, workspaceRoot)
                is Prerequisite.File -> {
                    val ok = Files.exists(Path.of(expand(p.path)))
                    Result(p, if (ok) Status.OK else Status.MISSING, hint)
                }
                is Prerequisite.BuildFileContains -> {
                    val file = p.files.map(workspaceRoot::resolve).firstOrNull(Files::isRegularFile)
                    val text = file?.let { runCatching { Files.readString(it) }.getOrNull() }
                    val ok = text != null && Regex(p.pattern).containsMatchIn(text)
                    // Every occurrence counts (a pom names the listener twice): the lowest decides the minimum, the highest the range.
                    val versions = if (ok && p.versionPattern != null) Regex(p.versionPattern).findAll(text!!).mapNotNull { it.groupValues.getOrNull(1) }.toList() else emptyList()
                    val version = versions.minWithOrNull(::compare)
                    when {
                        !ok -> Result(p, Status.MISSING, hint, detail = if (file == null) "none of ${p.files} exists" else null)
                        p.versionPattern == null -> Result(p, Status.OK, hint)
                        version == null -> Result(p, Status.MISSING, hint, detail = "${file!!.fileName} names no version")
                        p.minVersion != null && compare(version, p.minVersion) < 0 ->
                            Result(p, Status.TOO_OLD, hint, found = version, detail = "$version is below ${p.minVersion}")
                        else -> {
                            val low = ranged(p, hint, version, p.supported)
                            val high = versions.maxWithOrNull(::compare)!!
                            if (low.status == Status.OK && low.warning == null && high != version) ranged(p, hint, high, p.supported) else low
                        }
                    }
                }
            }
            val setupWillCreate = beforeSetup && p.satisfiedBy == SatisfiedBy.SETUP && result.status == Status.MISSING
            if (setupWillCreate) result.copy(status = Status.WILL_RUN_IN_SETUP) else result
        }
    }

    /**
     * The first of [Prerequisite.Tool.command] and its fallbacks that prints a version decides; a
     * later command is tried only when an earlier one gives none (`dotnet tool list --local`, then
     * `-g`). When none does, the last command's failure is reported.
     */
    private fun tool(p: Prerequisite.Tool, hint: String, os: Os, probe: VersionProbe, timeout: Duration, dir: Path): Result {
        var failure: Result? = null
        for (command in listOf(p.command) + p.fallbackCommands) {
            val result = probeOne(p, command, hint, os, probe, timeout, dir)
            if (result.found != null) return result
            failure = result
        }
        return failure!!
    }

    private fun probeOne(p: Prerequisite.Tool, command: List<String>, hint: String, os: Os, probe: VersionProbe, timeout: Duration, dir: Path): Result {
        val argv = DescriptorTemplate.executable(command, p.windowsExecutable, os)
        val shown = argv.joinToString(" ")
        // A `windows.executable` names a pub-global `.bat` shim; the same tool may be installed as an
        // `.exe` (scoop, a standalone build) that only the base name finds.
        val first = probe.run(argv, timeout, dir)
        val started = if (first == VersionProbe.Output.NotStarted && argv != command) probe.run(command, timeout, dir) else first
        val output = when (val out = started) {
            VersionProbe.Output.NotStarted -> return Result(p, Status.MISSING, hint, detail = "$shown could not be started")
            VersionProbe.Output.TimedOut -> return Result(p, Status.MISSING, hint, detail = "$shown timed out after ${timeout.toMillis()} ms")
            is VersionProbe.Output.Exited -> out
        }
        if (output.exitCode != 0) return Result(p, Status.MISSING, hint, detail = "$shown exited with ${output.exitCode}")
        // `java -version` prints to stderr.
        val pattern = Regex(p.versionPattern)
        val version = listOf(output.stdout, output.stderr).firstNotNullOfOrNull { pattern.find(it)?.groupValues?.getOrNull(1) }
            ?: return Result(p, Status.MISSING, hint, detail = "$shown printed no version")
        val tooOld = p.minVersion != null && compare(version, p.minVersion) < 0
        if (tooOld) return Result(p, Status.TOO_OLD, hint, found = version, detail = "$version is below ${p.minVersion}")
        return ranged(p, hint, version, p.supported)
    }

    /** OK inside [range] (or with none); outside it a warning, or Unsupported when the range refuses another major. */
    private fun ranged(p: Prerequisite, hint: String, version: String, range: SupportedRange?): Result {
        val outside = outsideRange(version, range) ?: return Result(p, Status.OK, hint, found = version)
        return if (range!!.refuseOutsideMajor && major(version) != major(range.from)) {
            Result(p, Status.UNSUPPORTED, hint, found = version, detail = "$version is $outside; the adapter refuses another major version")
        } else {
            Result(p, Status.OK, hint, found = version, warning = outside)
        }
    }

    private fun major(version: String): Int = version.substringBefore('.').takeWhile(Char::isDigit).toIntOrNull() ?: 0

    /** The warning for a [version] outside [range] (below `from` or at/above `before`); null inside it or with no range. */
    private fun outsideRange(version: String, range: SupportedRange?): String? =
        if (range == null || (compare(version, range.from) >= 0 && compare(version, range.before) < 0)) null
        else "outside the supported range ${range.label}"

    /** Dotted numeric versions, a missing segment as 0; a segment ends at its first non-digit. */
    private fun compare(a: String, b: String): Int {
        fun parts(v: String) = v.split('.').map { s -> s.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }
}
