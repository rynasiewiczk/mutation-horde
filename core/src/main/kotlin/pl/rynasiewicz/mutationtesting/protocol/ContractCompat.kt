package pl.rynasiewicz.mutationtesting.protocol

/** ADR 0005: the plugin supports the current contract version N and N-1; anything newer is refused, never read best-effort. */
object ContractCompat {
    sealed interface Verdict {
        data object Current : Verdict
        /** N-1: runs, with a deprecation notice. */
        data class Deprecated(val notice: String) : Verdict
        data class Refused(val message: String) : Verdict
    }

    /** [declared] is an adapter's `protocolVersion` (or a config's); [current] is the version this plugin speaks. */
    fun protocol(declared: Int, current: Int = ProtocolSchema.protocolVersion): Verdict = check("protocolVersion", declared, current)

    fun configVersion(declared: Int, current: Int): Verdict = check("configVersion", declared, current)

    private fun check(what: String, declared: Int, current: Int): Verdict = when {
        declared > current -> Verdict.Refused("$what $declared is newer than the $current this plugin supports; update the plugin.")
        declared < 1 -> Verdict.Refused("$what $declared is not a valid version.")
        declared == current -> Verdict.Current
        declared == current - 1 -> Verdict.Deprecated("$what $declared is deprecated; this plugin supports $current and $declared until ${current + 1} ships.")
        else -> Verdict.Refused("$what $declared is no longer supported (this plugin supports ${current - 1} and $current); update the adapter or config.")
    }
}
