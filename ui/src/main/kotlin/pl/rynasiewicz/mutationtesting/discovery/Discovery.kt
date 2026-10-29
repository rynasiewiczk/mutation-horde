package pl.rynasiewicz.mutationtesting.discovery

import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.NamingEntry
import pl.rynasiewicz.mutationtesting.config.NamingPattern
import pl.rynasiewicz.mutationtesting.config.NamingPresets
import pl.rynasiewicz.mutationtesting.config.Workspace
import java.nio.file.Files
import java.nio.file.Path

/**
 * A test related to a target, with every source that related it (`naming:<pattern>`, `listTargets`,
 * `learned:killed`, `learned:covered`). [stale] when a learned link's source changed since it was learned.
 */
data class RelatedTest(val path: String, val provenance: List<String>, val stale: Boolean = false) {
    val label: String get() = "$path (${provenance.joinToString()})" + if (stale) STALE else ""

    private companion object {
        const val STALE = " [stale]"
    }
}

/** A mutation target, possibly with no related test at all. */
data class DiscoveredTarget(val path: String, val tests: List<RelatedTest>)

/** Targets and their related tests, sorted by path so equal trees give equal results. */
data class Discovery(val targets: List<DiscoveredTarget>, val unmatchedTests: List<String>) {
    val unmatchedTargets: List<String> get() = targets.filter { it.tests.isEmpty() }.map { it.path }

    /** The tests for `${tests}`: those of [target], or of every target below it, each once. */
    fun testsFor(target: String): List<String> = targets
        .filter { it.path == target || it.path.startsWith(target + SEPARATOR) }
        .flatMap { t -> t.tests.map { it.path } }
        .distinct()
        .sorted()

    /** Adds [links] to their targets; a pair already related keeps its provenance and gains the learned one. */
    fun withLearned(links: List<LearnedLink>): Discovery {
        if (links.isEmpty()) return this
        val bySource = links.groupBy { it.source }
        val merged = targets.map { target ->
            val learned = bySource[target.path].orEmpty()
            if (learned.isEmpty()) return@map target
            val tests = target.tests.associateBy { it.path }.toMutableMap()
            for (link in learned) {
                val prior = tests[link.test]
                tests[link.test] = RelatedTest(
                    link.test,
                    (prior?.provenance.orEmpty() + link.kind.provenance).distinct().sorted(),
                    stale = (prior?.stale ?: false) || link.stale,
                )
            }
            target.copy(tests = tests.values.sortedBy { it.path })
        }
        val paired = merged.flatMap { t -> t.tests.map { it.path } }.toSet()
        return Discovery(merged, unmatchedTests.filter { it !in paired })
    }

    companion object {
        const val LIST_TARGETS = "listTargets"
        const val NAMING = "naming:"
        private const val SEPARATOR = "/"
        private const val TARGET_KEY = "target"
        private const val TESTS_KEY = "tests"

        /** An adapter's `listTargets` output (already checked against the protocol schema). */
        fun fromListTargets(json: String): Discovery = Discovery(
            ConfigJson.read(json).map { entry ->
                DiscoveredTarget(
                    entry.path(TARGET_KEY).asText(),
                    entry.path(TESTS_KEY).map { it.asText() }.distinct().sorted().map { RelatedTest(it, listOf(LIST_TARGETS)) },
                )
            }.sortedBy { it.path },
            emptyList(),
        )
    }
}

fun interface TargetDiscovery {
    fun discover(workspace: Workspace, root: Path): Discovery
}

/**
 * Targets come from the adapter's `listTargets` when it has one, otherwise from [discovery]; either
 * way the [learned] links are merged in.
 */
class RelatedTests(
    private val discovery: TargetDiscovery,
    private val learned: (Workspace, Path) -> List<LearnedLink> = { _, _ -> emptyList() },
    private val listTargets: (Workspace) -> Discovery,
) {
    fun of(workspace: Workspace, root: Path): Discovery {
        val base = if (workspace.adapter?.listTargets != null) listTargets(workspace) else discovery.discover(workspace, root)
        return base.withLearned(learned(workspace, root))
    }
}

/**
 * Default related-test discovery: the `sources` and `tests` globs give the targets and candidate
 * tests (pairing nothing on their own), and each naming entry pairs them by its placeholders.
 */
object DefaultDiscovery : TargetDiscovery {
    private const val SEPARATOR = '/'
    private const val DOT = '.'

    override fun discover(workspace: Workspace, root: Path): Discovery {
        val entries = NamingPresets.naming(workspace.tests).map(::Pairing)
        val files = workspaceFiles(root)
        val sourceIncludes = workspace.sources?.include.orEmpty()
        val testIncludes = workspace.tests?.include.orEmpty()
        val sources = select(files, sourceIncludes, workspace.sources?.exclude.orEmpty())
        val tests = select(files, testIncludes, workspace.tests?.exclude.orEmpty())

        val links = sortedMapOf<String, java.util.SortedMap<String, java.util.SortedSet<String>>>()
        for (pairing in entries) {
            val testBindings = tests.mapNotNull { test -> pairing.test.match(subject(test, testIncludes, pairing.test))?.let { test to it } }
            for (source in sources) {
                val sourceBindings = pairing.bind(source, sourceIncludes) ?: continue
                for ((test, bound) in testBindings) {
                    val shared = bound.keys intersect sourceBindings.keys
                    if (shared.all { bound[it] == sourceBindings[it] }) {
                        links.getOrPut(source) { sortedMapOf() }.getOrPut(test) { sortedSetOf() } += NAMING_PREFIX + pairing.entry.label
                    }
                }
            }
        }
        val paired = links.values.flatMap { it.keys }.toSet()
        return Discovery(
            sources.map { source -> DiscoveredTarget(source, links[source].orEmpty().map { (test, from) -> RelatedTest(test, from.toList()) }) },
            tests.filter { it !in paired },
        )
    }

    private const val NAMING_PREFIX = Discovery.NAMING

    private class Pairing(val entry: NamingEntry) {
        val source: NamingPattern? = entry.source?.let(NamingPattern::parse)
        val test: NamingPattern = NamingPattern.parse(entry.test)

        /** A source's placeholder values: from the source-side pattern, or from its own path for a string entry. */
        fun bind(path: String, includes: List<String>): Map<String, String>? {
            source?.let { return it.match(subject(path, includes, it)) }
            val below = below(path, includes)
            val file = below.substringAfterLast(SEPARATOR)
            return mapOf(
                NamingPattern.DIR to below.substringBeforeLast(SEPARATOR, ""),
                NamingPattern.NAME to file.substringBeforeLast(DOT),
                NamingPattern.EXT to file.substringAfterLast(DOT, ""),
            )
        }
    }

    /** What a pattern is matched against: the path below the include's fixed prefix, or just the file name when the pattern has no `/`. */
    private fun subject(path: String, includes: List<String>, pattern: NamingPattern): String {
        val below = below(path, includes)
        return if (SEPARATOR in pattern.text) below else below.substringAfterLast(SEPARATOR)
    }

    private fun below(path: String, includes: List<String>): String {
        val prefix = includes.firstOrNull { Glob.matches(it, path) }?.let(Glob::fixedPrefix).orEmpty()
        return if (prefix.isEmpty()) path else path.removePrefix(prefix).removePrefix(SEPARATOR.toString())
    }

    private fun select(files: List<String>, include: List<String>, exclude: List<String>) =
        files.filter { file -> include.any { Glob.matches(it, file) } && exclude.none { Glob.matches(it, file) } }

    /** Regular files under [root], as sorted `/` paths. Links to directories are not followed, so a link back into the tree cannot loop. */
    private fun workspaceFiles(root: Path): List<String> {
        if (!Files.isDirectory(root)) return emptyList()
        return Files.walk(root).use { paths -> paths.filter { Files.isRegularFile(it) }.toList() }
            .map { root.relativize(it).joinToString(SEPARATOR.toString()) }
            .sorted()
    }
}
