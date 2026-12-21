package pl.rynasiewicz.mutationtesting.controller

import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.history.HistoryEntry
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/** Why a target needs a run, highest priority first: when several apply, the earliest one is reported. */
enum class StaleReason {
    NO_RUN, RUN_DISCARDED, SOURCE_CHANGED, CONFIG_CHANGED, TESTS_CHANGED, PARTIAL_ONLY, DEPS_MAYBE, FRESH;

    /**
     * Neither fresh nor never run: a run exists but its inputs moved. [RUN_DISCARDED] is not stale either: the newest
     * run of the target was discarded or unreadable, so nothing says whether the stored score is out of date.
     */
    val stale: Boolean get() = this != NO_RUN && this != FRESH && this != RUN_DISCARDED
}

/**
 * A target's [reason] and what caused it: workspace paths for source and test changes, `key: old -> new`
 * for a changed fingerprint key, the missing field names for an entry written before they were recorded.
 */
data class Staleness(val reason: StaleReason, val changedPaths: List<String> = emptyList()) {
    companion object {
        val FRESH = Staleness(StaleReason.FRESH)
        val NO_RUN = Staleness(StaleReason.NO_RUN)
    }
}

/**
 * The inputs as they are now. [fingerprint] holds only the keys known now: a key missing here (the
 * adapter has not been described since the IDE started) is not compared. [allTests] is the discovered
 * test set, which an unrestricted run used in full.
 */
data class CurrentInputs(
    val watched: Map<String, String> = emptyMap(),
    val fingerprint: Map<String, String> = emptyMap(),
    val manifests: Map<String, String> = emptyMap(),
    val allTests: List<String> = emptyList(),
    val hashFiles: (Set<String>) -> Map<String, String> = { emptyMap() },
)

/** The files a workspace's `watch` globs match, by `/`-separated workspace-relative path, with a content hash each. */
object Watch {
    private val DEPENDENCY_DIRS = setOf("node_modules")


    /** With a [cache], the tree is walked only after [HashCache.structureChanged] and only changed files are reread. */
    fun fingerprint(root: Path, globs: List<String>, cache: HashCache? = null): Map<String, String> {
        if (globs.isEmpty() || !Files.isDirectory(root)) return emptyMap()
        val matchers = globs.map { FileSystems.getDefault().getPathMatcher("glob:$it") }
        // Installed dependencies are not inputs a glob such as `**/package.json` means to name, unless a glob says so.
        val skipped = DEPENDENCY_DIRS.filter { dir -> globs.none { dir in it } }
        val files = cache?.list(root) ?: HashCache.walkFiles(root)
        return files.mapNotNull { file ->
            val relative = root.relativize(file)
            if (relative.any { it.toString() in skipped }) return@mapNotNull null
            if (matchers.none { it.matches(relative) }) return@mapNotNull null
            val hash = if (cache != null) cache.hash(file) else runCatching { hash(Files.readAllBytes(file)) }.getOrNull()
            hash?.let { relative.joinToString("/") to it }
        }.toMap()
    }

    /**
     * The workspace-relative [paths] that are readable files under [root], with a content hash each.
     * A file that is gone or cannot be read is left out rather than failing the caller, and so is a path that is no
     * valid file name on this OS.
     */
    fun hashFiles(root: Path, paths: Set<String>, cache: HashCache? = null): Map<String, String> = paths.mapNotNull { path ->
        val file = runCatching { root.resolve(path) }.getOrNull() ?: return@mapNotNull null
        val hash = if (cache != null) cache.hash(file) else runCatching { hash(Files.readAllBytes(file)) }.getOrNull()
        hash?.let { path to it }
    }.toMap()

    /** SHA-256 of [bytes] with every CRLF read as LF, so a checkout with other line endings hashes the same. */
    fun hash(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(normalizeLineEndings(bytes)).joinToString("") { "%02x".format(it) }

    private fun normalizeLineEndings(bytes: ByteArray): ByteArray =
        String(bytes, Charsets.ISO_8859_1).replace("\r\n", "\n").toByteArray(Charsets.ISO_8859_1)
}

/**
 * Content hashes reused while a file's mtime and size are unchanged and no VFS event named it, plus
 * each root's file listing, reused until a file is created, deleted or moved. Keeps a refresh after an
 * edit from rereading or rewalking the whole workspace.
 */
class HashCache(
    private val read: (Path) -> ByteArray = Files::readAllBytes,
    private val walk: (Path) -> List<Path> = ::walkFiles,
) {
    private data class Entry(val mtime: Long, val size: Long, val hash: String)

    private val hashes = java.util.concurrent.ConcurrentHashMap<Path, Entry>()
    private val listings = java.util.concurrent.ConcurrentHashMap<Path, List<Path>>()

    /** The file's content hash, or null when it is gone or unreadable. */
    fun hash(file: Path): String? {
        val key = file.toAbsolutePath().normalize()
        val (mtime, size) = runCatching { Files.getLastModifiedTime(key).toMillis() to Files.size(key) }.getOrNull() ?: return null.also { hashes.remove(key) }
        hashes[key]?.takeIf { it.mtime == mtime && it.size == size }?.let { return it.hash }
        val hash = runCatching { Watch.hash(read(key)) }.getOrNull() ?: return null
        hashes[key] = Entry(mtime, size, hash)
        return hash
    }

    fun list(root: Path): List<Path> = listings.computeIfAbsent(root.toAbsolutePath().normalize()) { walk(it) }

    /** Paths a VFS content event named: their next [hash] rereads them. */
    fun invalidate(paths: Collection<Path>) = paths.forEach { hashes.remove(it.toAbsolutePath().normalize()) }

    /** A file was created, deleted or moved: the next [list] walks again. */
    fun structureChanged() = listings.clear()

    companion object {
        fun walkFiles(root: Path): List<Path> = Files.walk(root).use { paths -> paths.filter(Files::isRegularFile).toList() }
    }
}

/**
 * Why [lastFullRun] no longer describes the code, or [Staleness.FRESH] when its inputs are unchanged
 * (content, not mtime). While the target runs, the tool's own in-place edits never make it stale. With
 * no `watch` globs on either side, the run's report files are compared instead, so the badge agrees
 * with the editor highlights that drop on the same edit. An `untracked` fingerprint value is never
 * equal to anything, and an entry missing a recorded field reads as [StaleReason.CONFIG_CHANGED].
 *
 * A partial run (sampled, user-narrowed or a subset rerun) never clears staleness: when
 * [lastPartialRun] is newer than [lastFullRun] and its own inputs are unchanged, the target is
 * [StaleReason.PARTIAL_ONLY], keeping the full run's changed paths.
 *
 * With a [scope], a run of several files (comma-separated targets, or a folder) is judged for the
 * scope's path alone: other files the run covered, and tests related only to them, are not its inputs. A shared input (a watched file outside every listed target, a test used because the run was
 * unrestricted) still counts for each.
 *
 * [deps] is the opt-in transitive check: only an otherwise FRESH target can be
 * [StaleReason.DEPS_MAYBE], so it never hides a stronger reason.
 */
fun staleness(
    lastFullRun: HistoryEntry?,
    current: CurrentInputs,
    running: Boolean,
    lastPartialRun: HistoryEntry? = null,
    deps: DepsCheck? = null,
    scope: StaleScope? = null,
): Staleness {
    if (running) return if (lastFullRun == null && lastPartialRun == null) Staleness.NO_RUN else Staleness.FRESH
    val full = lastFullRun?.let { changes(it, current, scope) } ?: Staleness.NO_RUN
    val partial = lastPartialRun?.takeIf { lastFullRun == null || it.finishedAtMillis > lastFullRun.finishedAtMillis }
    if (partial != null && full.reason != StaleReason.FRESH && changes(partial, current, scope).reason == StaleReason.FRESH) {
        return Staleness(StaleReason.PARTIAL_ONLY, full.changedPaths)
    }
    if (full.reason != StaleReason.FRESH || deps == null) return full
    val changed = deps.reachable().filter { deps.modifiedAfter(it, lastFullRun!!.verifiedSinceMillis) }.sorted()
    return if (changed.isEmpty()) full else Staleness(StaleReason.DEPS_MAYBE, changed)
}

/** The path a target is judged for, and the tests discovery relates to it. */
data class StaleScope(val path: String, val ownTests: Set<String>)

/**
 * [entry] and [current] without the inputs that belong only to other files the entry ran: those under
 * another listed target, or under a listed folder but outside the scope's path.
 */
private fun scoped(entry: HistoryEntry, current: CurrentInputs, scope: StaleScope?): Pair<HistoryEntry, CurrentInputs> {
    val listed = entry.target.orEmpty().split(TARGET_SEPARATOR).map { it.trim() }.filter { it.isNotEmpty() }
    if (scope == null || listed.all { it == scope.path }) return entry to current
    // A selected test the scope's path does not relate to was there for another file of the run.
    fun ownTest(path: String, test: UsedTest) = path in scope.ownTests || UsedTests.ALL in test.provenance
    val otherTests = entry.tests.orEmpty().filterNot { (path, test) -> ownTest(path, test) }.keys
    fun own(key: String) = key !in otherTests && (encloses(scope.path, key) || listed.none { encloses(it, key) })
    val narrowed = entry.copy(
        watched = entry.watched.filterKeys(::own),
        sources = entry.sources.filterKeys(::own),
        tests = entry.tests?.filter { (path, test) -> ownTest(path, test) },
    )
    return narrowed to current.copy(watched = current.watched.filterKeys(::own))
}

/**
 * The transitive-import check, off unless the workspace sets `staleness.transitiveDepth`. A file up to
 * [depth] imports away from [roots] (the target's own files, never counted themselves) that was
 * modified after the run started makes the result only maybe current: an import can change behaviour without
 * a test or the target changing. [modifiedAfter] compares mtimes, which is enough for a "maybe".
 */
data class DepsCheck(
    val roots: Set<String>,
    val depth: Int,
    val imports: (String) -> List<String>,
    val modifiedAfter: (String, Long) -> Boolean,
) {
    fun reachable(): Set<String> {
        val seen = roots.toMutableSet()
        var frontier = roots
        repeat(depth) {
            frontier = frontier.flatMap(imports).filter(seen::add).toSet()
        }
        return seen - roots
    }
}

/** An adapter's `listImports` output: a JSON object of workspace path to the paths it imports. */
object ImportGraph {
    /**
     * The graph, or an empty one when the output is not that shape or names a path that is not workspace-relative
     * with `/` separators (absolute, drive-lettered, or with a backslash), so DEPS_MAYBE stays
     * silent rather than wrong.
     */
    fun parse(output: String): Map<String, List<String>> = runCatching {
        val tree = ConfigJson.mapper.readTree(output)
        require(tree.isObject)
        tree.fields().asSequence().associate { (file, imports) ->
            require(imports.isArray && imports.all { it.isTextual })
            require(workspaceRelative(file) && imports.all { workspaceRelative(it.asText()) })
            file to imports.map { it.asText() }
        }
    }.getOrDefault(emptyMap())
}

private fun workspaceRelative(path: String): Boolean =
    path.isNotEmpty() && '\\' !in path && !path.startsWith("/") && path.getOrNull(1) != ':'

private fun changes(run:HistoryEntry, now: CurrentInputs, scope: StaleScope?): Staleness {
    val (entry, current) = scoped(run, now, scope)
    return listOfNotNull(
        sourceChange(entry, current),
        configChange(entry, current),
        testsChange(entry, current, scope),
    ).minByOrNull { it.reason.ordinal } ?: Staleness.FRESH
}

private fun sourceChange(last: HistoryEntry, current: CurrentInputs): Staleness? {
    val changed = differing(last.watched, current.watched).ifEmpty {
        if (current.watched.isEmpty() && last.sources.isNotEmpty()) differing(last.sources, current.hashFiles(last.sources.keys)) else emptyList()
    }
    return changed.takeIf { it.isNotEmpty() }?.let { Staleness(StaleReason.SOURCE_CHANGED, it) }
}

private fun configChange(last: HistoryEntry, current: CurrentInputs): Staleness? {
    val missing = listOfNotNull(
        "fingerprint".takeIf { last.fingerprint == null },
        "tests".takeIf { last.tests == null },
        "manifests".takeIf { last.manifests == null },
    )
    if (missing.isNotEmpty()) return Staleness(StaleReason.CONFIG_CHANGED, missing.map { "$it: not recorded" })
    return configStaleness(last.fingerprint!!.keys, current.fingerprint)
}

/**
 * [StaleReason.CONFIG_CHANGED] naming each key whose value differs, appeared, or is untracked on
 * either side; a key the current fingerprint lacks is not compared, except [Fingerprint.ADAPTER_FILES]:
 * a stamp that disappeared means the adapter's files changed under the recorded results, but only when the
 * current fingerprint knows the adapter at all: without a cached `describe` the adapter id is missing and so is
 * the stamp, which says nothing about the files.
 */
internal fun configStaleness(old: Map<String, String>, now: Map<String, String>): Staleness? {
    val changed = (old.keys + now.keys).sorted().filter { key ->
        val before = old[key]
        val after = now[key]
        val removedStamp = key == Fingerprint.ADAPTER_FILES && before != null && after == null && AdapterDescription.ADAPTER_ID in now
        removedStamp || before == AdapterDescription.UNTRACKED || (after != null && (after == AdapterDescription.UNTRACKED || after != before))
    }
    return changed.takeIf { it.isNotEmpty() }?.let { keys -> Staleness(StaleReason.CONFIG_CHANGED, keys.map { "$it: ${old[it] ?: NONE} -> ${now[it] ?: NONE}" }) }
}

private fun testsChange(last: HistoryEntry, current: CurrentInputs, scope: StaleScope?): Staleness? {
    val tests = last.tests ?: return null
    val recorded = tests.mapValues { it.value.hash }
    val changedTests = if (recorded.isEmpty()) emptyList() else differing(recorded, current.hashFiles(recorded.keys).filterKeys { it in recorded })
    val unrestricted = tests.isNotEmpty() && tests.values.all { UsedTests.ALL in it.provenance }
    // A discovery selection used every test related then; one related now and not used is added. A user
    // narrowing left tests out on purpose, so its missing tests are not.
    val selectedByDiscovery = !unrestricted && !(last.narrowed ?: last.testsRestricted)
    val added = when {
        unrestricted -> current.allTests.filter { it !in recorded }
        selectedByDiscovery && scope != null -> scope.ownTests.filter { it !in recorded }
        else -> emptyList()
    }
    val manifests = differing(last.manifests.orEmpty(), current.manifests)
    val changed = (changedTests + added + manifests).distinct().sorted()
    return changed.takeIf { it.isNotEmpty() }?.let { Staleness(StaleReason.TESTS_CHANGED, it) }
}

/** Keys added, removed or with a different value, sorted. */
private fun differing(before: Map<String, String>, after: Map<String, String>): List<String> =
    (before.keys + after.keys).filter { before[it] != after[it] }.sorted()

private const val NONE = "none"

private fun encloses(folder: String, path: String) = folder.isEmpty() || path == folder || path.startsWith("$folder/")

private const val TARGET_SEPARATOR = ","
