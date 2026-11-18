package pl.rynasiewicz.mutationtesting.cli

import pl.rynasiewicz.mutationtesting.controller.EntryPoint
import pl.rynasiewicz.mutationtesting.controller.ReuseWiring

/** The options of a CLI run. Reuse is off unless `--reuse` is given (ADR 0030); the IDE has the opposite default. */
data class RunOptions(val reuse: Boolean) {
    companion object {
        const val REUSE = "--reuse"

        /** Throws [IllegalArgumentException] naming an option it does not know. */
        fun parse(args: List<String>): RunOptions {
            args.firstOrNull { it != REUSE }?.let { throw IllegalArgumentException("unknown option: $it") }
            return RunOptions(ReuseWiring.wanted(EntryPoint.CLI, explicit = if (REUSE in args) true else null))
        }
    }
}
