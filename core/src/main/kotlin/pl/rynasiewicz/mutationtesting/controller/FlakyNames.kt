package pl.rynasiewicz.mutationtesting.controller

/**
 * The flaky test names of a run: every `flakyTests` event, plus the `flaky test: <name>` warnings that adapters
 * predating the event send, each name once and sorted. Pure.
 */
object FlakyNames {
    fun of(events: List<AdapterEvent>): List<String> =
        (events.filterIsInstance<AdapterEvent.FlakyTests>().flatMap { it.names } +
            fromWarningLines(events.filterIsInstance<AdapterEvent.Warning>().map { it.message })).distinct().sorted()

    /** The names in warning lines ending `flaky test: <name>`, any prefix before it ignored; the other lines are skipped. */
    fun fromWarningLines(lines: List<String>): List<String> = lines.mapNotNull(::legacyName).distinct().sorted()

    /** The name a legacy warning carries, or null when [line] is not one. */
    fun legacyName(line: String): String? = LEGACY.find(line)?.groupValues?.get(1)?.trim()

    private val LEGACY = Regex("""flaky test: (.+)$""")
}
