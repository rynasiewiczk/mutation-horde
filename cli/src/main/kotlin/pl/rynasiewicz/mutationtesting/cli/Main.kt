package pl.rynasiewicz.mutationtesting.cli

import kotlin.system.exitProcess

/** The CLI exit code for a usage error (ADR 0029). */
const val EXIT_USAGE = 64

/** Entry point of the `mutation-controller` launcher; the commands are added by later tasks. */
fun main(args: Array<String>) {
    System.err.println("usage: mutation-controller <command> (no commands are available yet)")
    exitProcess(EXIT_USAGE)
}
