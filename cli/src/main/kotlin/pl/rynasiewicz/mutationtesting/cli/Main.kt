package pl.rynasiewicz.mutationtesting.cli

import pl.rynasiewicz.mutationtesting.controller.CancelToken
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** The CLI exit code for a usage error (ADR 0029). */
const val EXIT_USAGE = 64

internal const val USAGE = "usage: mutation-controller run --workspace <name> --target <target> [--break <0-100>] [--covered-score[=true|false]] [--report-out <file>] [--since <base-ref> [--max-survivors <n>]] [--reuse] [--ratchet <baseline-run-id|latest-full> [--max-drop <points>] [--min-overlap <0-1>] [--max-new-survivors <n>]]" +
    "\n  full run: --break gates the score; diff run (--since): --max-survivors gates the count of undetected mutants on changed lines (--break is an error there)"
private const val INTERRUPT_WAIT_SECONDS = 15L

/** Entry point of the `mutation-controller` launcher. The project is the working directory. */
fun main(args: Array<String>) {
    if (args.firstOrNull() == "export-html") {
        exitProcess(ExportHtml(Path.of("").toAbsolutePath(), System.out, System.err).run(args.drop(1)))
    }
    if (args.firstOrNull() != "run") {
        System.err.println(USAGE)
        System.err.println(EXPORT_USAGE)
        exitProcess(EXIT_USAGE)
    }
    val options = try {
        HeadlessOptions.parse(args.drop(1))
    } catch (e: IllegalArgumentException) {
        System.err.println("error: ${e.message}")
        System.err.println(USAGE)
        exitProcess(EXIT_USAGE)
    }
    val cancel = CancelToken()
    val done = CountDownLatch(1)
    // Ctrl-C: cancel the run, which kills the adapter's process tree, wait for that, then leave with 130.
    Runtime.getRuntime().addShutdownHook(
        Thread {
            if (done.count > 0) {
                cancel.cancel()
                if (!done.await(INTERRUPT_WAIT_SECONDS, TimeUnit.SECONDS)) System.err.println("interrupted; cleanup did not finish")
                Runtime.getRuntime().halt(HeadlessRun.EXIT_INTERRUPTED)
            }
        },
    )
    val code = try {
        HeadlessRun(Path.of("").toAbsolutePath(), System.out, System.err).run(options, cancel)
    } finally {
        done.countDown()
    }
    exitProcess(code)
}
