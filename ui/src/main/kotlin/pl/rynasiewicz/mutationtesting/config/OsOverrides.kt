package pl.rynasiewicz.mutationtesting.config

/**
 * The adapter as it runs on [os]: each command the matching override gives replaces the adapter's,
 * its `executable` replaces the first element of every other command, its env entries replace the
 * adapter's entries of the same name, and everything else is kept.
 */
fun Adapter.forOs(os: Os): Adapter {
    val override = if (os == Os.WINDOWS) windows else unix
    val executable = override?.executable
    fun pick(own: List<String>?, base: List<String>?): List<String>? =
        own ?: if (executable == null || base.isNullOrEmpty()) base else listOf(executable) + base.drop(1)
    return copy(
        prepare = pick(override?.prepare, prepare),
        listTargets = pick(override?.listTargets, listTargets),
        describe = pick(override?.describe, describe),
        listImports = pick(override?.listImports, listImports),
        run = pick(override?.run, run),
        cleanup = pick(override?.cleanup, cleanup),
        env = if (override?.env == null) env else (env.orEmpty() + override.env),
        windows = null,
        unix = null,
    )
}
