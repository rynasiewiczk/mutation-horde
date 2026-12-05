package pl.rynasiewicz.mutationtesting.discovery

import pl.rynasiewicz.mutationtesting.controller.StartFailure
import com.fasterxml.jackson.databind.JsonNode
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.NamingEntry
import pl.rynasiewicz.mutationtesting.config.NamingPattern
import pl.rynasiewicz.mutationtesting.config.NamingPresets
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.protocol.ProtocolSchema
import java.nio.file.Files
import java.nio.file.FileVisitResult
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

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

/**
 * The tests a run passes in `${tests}`. [restricted] when they are a selection; an unrestricted run
 * used the full test set, so only it may remove learned links.
 */
data class TestSelection(val tests: List<String>, val restricted: Boolean, val provenance: Map<String, List<String>> = emptyMap())

/**
 * Targets and their related tests, sorted by path so equal trees give equal results. [allTests] is the
 * full test set (`tests.include` minus `tests.exclude`).
 */
data class Discovery(
    val targets: List<DiscoveredTarget>,
    val unmatchedTests: List<String>,
    val allTests: List<String> = emptyList(),
    /** Why discovery fell back to the built-in rules, shown to the user. */
    val problems: List<String> = emptyList(),
    /** Set when `listTargets` could not be launched; the typed form of the matching entry in [problems]. */
    val startFailure: StartFailure? = null,
) {
    val unmatchedTargets: List<String> get() = targets.filter { it.tests.isEmpty() }.map { it.path }

    /** The tests for `${tests}`: those of [target], or of every target below it, each once. */
    fun testsFor(target: String): List<String> = related(target).map { it.path }.distinct().sorted()

    /**
     * The tests a run on [target] selects. A target with no related test of its own (only `always`
     * tests, or only stale learned links) selects none and cannot run: it never falls back to [allTests].
     */
    fun select(target: String): TestSelection {
        val related = related(target)
        if (related.none(::stands)) return TestSelection(emptyList(), restricted = true)
        val provenance = related.groupBy { it.path }.mapValues { (_, tests) -> tests.flatMap { it.provenance }.distinct() }
        return TestSelection(provenance.keys.sorted(), restricted = true, provenance)
    }

    private fun related(target: String) = targets
        .filter { target.isEmpty() || it.path == target || it.path.startsWith(target + SEPARATOR) }
        .flatMap { it.tests }

    /** Whether [test] relates on evidence of its own: not only `always`, and not only stale learned links. */
    fun stands(test: RelatedTest): Boolean {
        val own = test.provenance.filter { it != ALWAYS }
        val learned = own.filter { it in LEARNED }
        return (own - learned.toSet()).isNotEmpty() || (learned.isNotEmpty() && !test.stale)
    }

    /**
     * Adds [links] to the deepest target enclosing their source, so folder and package targets keep
     * them; a pair already related keeps its provenance and gains the learned one.
     */
    fun withLearned(links: List<LearnedLink>): Discovery {
        if (links.isEmpty()) return this
        val byTarget = links.groupBy { link ->
            targets.filter { link.source == it.path || link.source.startsWith(it.path + SEPARATOR) }.maxByOrNull { it.path.length }?.path
        }
        val merged = targets.map { target ->
            val learned = byTarget[target.path].orEmpty()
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
        return copy(targets = merged, unmatchedTests = unmatchedTests.filter { it !in paired })
    }

    /** Adds the [always] tests to every target and records [allTests]. */
    fun withTestSet(always: List<String>, allTests: List<String>): Discovery {
        val merged = targets.map { target ->
            val tests = target.tests.associateBy { it.path }.toMutableMap()
            for (test in always) {
                val prior = tests[test]
                tests[test] = RelatedTest(test, (prior?.provenance.orEmpty() + ALWAYS).distinct().sorted(), prior?.stale ?: false)
            }
            target.copy(tests = tests.values.sortedBy { it.path })
        }
        return copy(targets = merged, unmatchedTests = unmatchedTests.filter { it !in always }, allTests = allTests)
    }

    companion object {
        const val LIST_TARGETS = "listTargets"
        const val NAMING = "naming:"
        const val ALWAYS = "always"
        private val LEARNED = LinkKind.entries.map { it.provenance }.toSet()
        private const val SEPARATOR = "/"
        private const val TARGET_KEY = "target"
        private const val TESTS_KEY = "tests"

        /** An adapter's `listTargets` output; throws [TargetsRejected] unless it passes the protocol schema. */
        fun fromListTargets(json: String): Discovery {
            val tree = runCatching { ConfigJson.read(json) }.getOrElse { throw TargetsRejected(listOf(it.message.orEmpty())) }
            val errors = ProtocolSchema.validateTargets(tree)
            if (errors.isNotEmpty()) throw TargetsRejected(errors.map { "${it.pointer} ${it.message}" })
            return read(tree)
        }

        private fun read(tree: JsonNode): Discovery = Discovery(
            tree.map { entry ->
                DiscoveredTarget(
                    entry.path(TARGET_KEY).asText(),
                    entry.path(TESTS_KEY).map { it.asText() }.distinct().sorted().map { RelatedTest(it, listOf(LIST_TARGETS)) },
                )
            }.sortedBy { it.path },
            emptyList(),
        )
    }
}

class TargetsRejected(val errors: List<String>) :
    IllegalArgumentException("listTargets output was rejected: " + errors.joinToString("; "))

fun interface TargetDiscovery {
    fun discover(workspace: Workspace, root: Path): Discovery
}

/**
 * Targets come from the adapter's `listTargets` when it has one, otherwise from [discovery]; either
 * way the [learned] links and the `tests.always` tests are merged in.
 */
class RelatedTests(
    private val discovery: TargetDiscovery,
    private val learned: (Workspace, Path) -> List<LearnedLink> = { _, _ -> emptyList() },
    private val listTargets: (Workspace) -> Discovery,
) {
    fun of(workspace: Workspace, root: Path): Discovery {
        val base = if (workspace.adapter?.listTargets == null) {
            discovery.discover(workspace, root)
        } else {
            try {
                listTargets(workspace)
            } catch (e: TargetsRejected) {
                discovery.discover(workspace, root).copy(problems = listOf(e.message!!))
            }
        }
        val (always, allTests) = DefaultDiscovery.testSet(workspace, root)
        return base.withLearned(learned(workspace, root).filter { DefaultDiscovery.isCandidateTest(workspace, it.test) })
            .withTestSet(always, allTests)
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
        val sourceIncludes = workspace.sources?.include.orEmpty()
        val testIncludes = workspace.tests?.include.orEmpty()
        val files = workspaceFiles(root, sourceIncludes + testIncludes)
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

    /** The `tests.always` tests and the full test set, both minus `tests.exclude`. */
    fun testSet(workspace: Workspace, root: Path): Pair<List<String>, List<String>> {
        val include = workspace.tests?.include.orEmpty()
        val always = workspace.tests?.always.orEmpty()
        if (include.isEmpty() && always.isEmpty()) return emptyList<String>() to emptyList()
        val exclude = workspace.tests?.exclude.orEmpty()
        val files = workspaceFiles(root, include + always)
        return select(files, always, exclude) to select(files, include, exclude)
    }

    /** Whether [path] passes the tests globs; an absent include (a `listTargets` adapter) admits any path. */
    /** Whether workspace-relative [path] matches the workspace's source globs and no source exclude. */
    fun isSource(workspace: Workspace, path: String): Boolean =
        workspace.sources?.include.orEmpty().any { Glob.matches(it, path) } && workspace.sources?.exclude.orEmpty().none { Glob.matches(it, path) }

    /**
     * Whether the workspace claims [path] as a source or a test. Among nested workspace roots, a file
     * belongs to the deepest workspace claiming it, so a C# file under a nested Dart root stays with
     * the enclosing C# workspace.
     */
    fun owns(workspace: Workspace, path: String): Boolean = isSource(workspace, path) || isCandidateTest(workspace, path)

    fun isCandidateTest(workspace: Workspace, path: String): Boolean {
        val include = workspace.tests?.include
        return (include == null || include.any { Glob.matches(it, path) }) &&
            workspace.tests?.exclude.orEmpty().none { Glob.matches(it, path) }
    }

    /**
     * Whether [path] is on the test side of a workspace that declares its tests: a candidate test, or a non-source file
     * below the literal directory of a tests glob (a shared helper such as `test/helpers/fake.dart`). A glob with no
     * literal directory contributes only the files it matches.
     */
    fun isTestSide(workspace: Workspace, path: String): Boolean {
        val include = workspace.tests?.include ?: return false
        if (isCandidateTest(workspace, path)) return true
        if (isSource(workspace, path) || workspace.tests?.exclude.orEmpty().any { Glob.matches(it, path) }) return false
        return include.map(Glob::fixedPrefix).any { it.isNotEmpty() && path.startsWith("$it/") }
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

    /** The workspace's `sources` files (include minus exclude), as sorted `/` paths. */
    fun sourceFiles(workspace: Workspace, root: Path): List<String> {
        val include = workspace.sources?.include.orEmpty()
        return select(workspaceFiles(root, include), include, workspace.sources?.exclude.orEmpty())
    }

    private fun select(files: List<String>, include: List<String>, exclude: List<String>) = files.filter { isSource(it, include, exclude) }

    /** The one rule for a `sources` file: matches an include glob and no exclude glob. */
    fun isSource(file: String, include: List<String>, exclude: List<String>): Boolean =
        include.any { Glob.matches(it, file) } && exclude.none { Glob.matches(it, file) }

    /**
     * Regular files under [root], as sorted `/` paths, skipping directories no [includes] glob could
     * reach (`build/`, `.dart_tool/`). Links to directories are not followed, so a link back into the
     * tree cannot loop.
     */
    internal fun workspaceFiles(root: Path, includes: List<String>): List<String> {
        if (!Files.isDirectory(root)) return emptyList()
        val files = mutableListOf<String>()
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                val rel = relative(root, dir)
                return if (includes.any { Glob.couldMatchBelow(it, rel) }) FileVisitResult.CONTINUE else FileVisitResult.SKIP_SUBTREE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile) files += relative(root, file)
                return FileVisitResult.CONTINUE
            }
        })
        return files.sorted()
    }

    private fun relative(root: Path, path: Path) =
        if (path == root) "" else root.relativize(path).joinToString(SEPARATOR.toString())
}
