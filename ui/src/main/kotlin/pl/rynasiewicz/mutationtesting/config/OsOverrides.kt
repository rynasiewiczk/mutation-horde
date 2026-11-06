package pl.rynasiewicz.mutationtesting.config

/**
 * The adapter as it runs on [os]: each command the matching override gives replaces the adapter's,
 * its env entries replace the adapter's entries of the same name, and everything else is kept.
 */
fun Adapter.forOs(os: Os): Adapter {
    val override = if (os == Os.WINDOWS) windows else unix
    return copy(
        prepare = override?.prepare ?: prepare,
        listTargets = override?.listTargets ?: listTargets,
        describe = override?.describe ?: describe,
        listImports = override?.listImports ?: listImports,
        run = override?.run ?: run,
        cleanup = override?.cleanup ?: cleanup,
        env = if (override?.env == null) env else (env.orEmpty() + override.env),
        windows = null,
        unix = null,
    )
}
