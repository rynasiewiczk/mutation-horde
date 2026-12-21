package pl.rynasiewicz.mutationtesting.wizard

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * A workspace the wizard proposes for a marker root. [root] is forward-slash and relative to the
 * project, `.` for the project itself; [checked] is the pre-checked state the user then edits.
 */
data class WorkspaceProposal(val name: String, val root: String, val descriptor: AdapterDescriptor, val checked: Boolean)

/** A marker root a descriptor's skip rule withdrew; shown to the user, never proposed. */
data class SkippedRoot(val root: String, val descriptor: AdapterDescriptor, val reason: String)

/** Finds build markers below a project and turns them into workspace proposals. */
object WorkspaceDetection {
    enum class Fallback { MANUAL, CUSTOM }

    data class Detected(val proposals: List<WorkspaceProposal>, val skipped: List<SkippedRoot>) {
        /** With nothing to propose, the user picks a bundled adapter and a root, or writes a custom adapter. */
        val fallbacks: List<Fallback> = if (proposals.isEmpty()) listOf(Fallback.MANUAL, Fallback.CUSTOM) else emptyList()
    }

    /** Folders never searched: build output, tool caches, installed dependencies, adapters the wizard extracted, VCS metadata. */
    private val skippedNames = setOf("build", ".dart_tool", ".git", "node_modules")

    private fun skippedDir(dir: Path): Boolean {
        val name = dir.fileName?.toString() ?: return false
        return name in skippedNames || (name == "adapters" && dir.parent?.fileName?.toString() == ".mutation")
    }

    /**
     * Every directory under [projectRoot] holding a descriptor's marker becomes a proposal; only the
     * one at [mainRoot] (the IDE's main module) is checked. Symlinks are not followed. [checkCanceled]
     * runs once per directory visited and stops the walk by throwing.
     */
    fun detect(projectRoot: Path, descriptors: List<AdapterDescriptor>, mainRoot: Path?, checkCanceled: () -> Unit = {}): Detected {
        val base = projectRoot.toAbsolutePath().normalize()
        val main = mainRoot?.toAbsolutePath()?.normalize()
        val found = mutableListOf<Pair<Path, AdapterDescriptor>>()
        val skipped = mutableListOf<SkippedRoot>()
        // Fallback candidates per descriptor, combined into one workspace at their common ancestor.
        val candidates = linkedMapOf<AdapterDescriptor, MutableList<Path>>()
        Files.walkFileTree(
            base,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    checkCanceled()
                    if (dir != base && skippedDir(dir)) return FileVisitResult.SKIP_SUBTREE
                    descriptors.forEach { d ->
                        when (val detection = d.detect(dir)) {
                            Detection.Match -> found += dir to d
                            is Detection.Skipped -> skipped += SkippedRoot(relative(base, dir), d, detection.reason)
                            Detection.NoMarker -> Unit
                        }
                        if (d.isFallbackCandidate(dir) && !d.isSuppressed(dir, base)) candidates.getOrPut(d) { mutableListOf() }.add(dir)
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
            },
        )
        candidates.forEach { (d, dirs) ->
            val root = dirs.reduce(::commonAncestor)
            if (found.none { it.first == root && it.second == d }) found += root to d
        }
        val roots = found.map { relative(base, it.first) }
        val names = names(base, roots)
        val repeated = names.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        val proposals = found.mapIndexed { i, (dir, d) ->
            // Two descriptors marking one root (pom.xml beside build.gradle) still get distinct names.
            val name = if (names[i] in repeated) "${names[i]}-${d.id}" else names[i]
            WorkspaceProposal(name, roots[i], d, dir == main)
        }
        return Detected(proposals.sortedBy { it.root }, skipped.sortedBy { it.root })
    }

    /** Header of the workspaces table's checkbox column. */
    const val INCLUDE_COLUMN = "Include"

    /** Opening line of the Workspaces step. */
    const val HEADER = "Choose the folders to mutation-test. Each checked row becomes one workspace in the generated config."

    /** Shown when detection proposed nothing; the markers come from each descriptor's `markers` field. */
    fun emptyStateText(descriptors: List<AdapterDescriptor>): String {
        val markers = descriptors.flatMap { it.markers }.distinct().joinToString(", ")
        return "No supported project was found. The wizard looks for $markers. Add a workspace by hand, or write a custom adapter."
    }

    /** One plain sentence for a root a descriptor's skip rule withdrew. */
    fun skipSentence(skipped: SkippedRoot): String {
        val folder = if (skipped.root == ".") "The project folder" else skipped.root
        val reason = skipped.reason.trim().trimEnd('.')
        return "$folder was not proposed for ${skipped.descriptor.displayName}. $reason."
    }

    /** A chosen workspace; a null [descriptor] is a custom adapter, whose files are unknown. */
    data class Selected(val name: String, val root: String, val descriptor: AdapterDescriptor?)

    /** [errors] block a confirmed selection; [notes] only inform. */
    data class Overlaps(val errors: List<String>, val notes: List<String>)

    /**
     * Pairs of [workspaces] whose roots are equal or nested. Such a pair is an error when both use the
     * same adapter, their source or test globs share a file extension, or either's extensions are
     * unknown (a custom adapter, a glob with no literal extension). Otherwise no file can be mutated
     * by both, so the pair is only noted; the runtime gives each file to the deepest root whose
     * sources match it.
     */
    fun overlaps(workspaces: List<Selected>): Overlaps {
        val errors = mutableListOf<String>()
        val notes = mutableListOf<String>()
        for (i in workspaces.indices) for (j in i + 1 until workspaces.size) {
            val a = workspaces[i]
            val b = workspaces[j]
            val (outer, inner) = when {
                contains(a.root, b.root) -> a to b
                contains(b.root, a.root) -> b to a
                else -> continue
            }
            if (disjoint(a.descriptor, b.descriptor)) {
                notes += "${inner.name} (${inner.root}) is nested in ${outer.name} (${outer.root}); their adapters mutate different file types"
            } else {
                errors += "Workspaces ${a.name} (${a.root}) and ${b.name} (${b.root}) have overlapping roots"
            }
        }
        return Overlaps(errors, notes)
    }

    private fun disjoint(a: AdapterDescriptor?, b: AdapterDescriptor?): Boolean {
        if (a == null || b == null || a.id == b.id) return false
        val ea = extensions(a) ?: return false
        val eb = extensions(b) ?: return false
        return ea.intersect(eb).isEmpty()
    }

    /** File extensions of the descriptor's `sources.include` and `tests.include` globs; null when any glob has none. */
    internal fun extensions(d: AdapterDescriptor): Set<String>? {
        val globs = listOf("sources", "tests").flatMap { section -> d.workspace.path(section).path("include").map { it.asText() } }
        if (globs.isEmpty()) return null
        return globs.map { glob ->
            val ext = glob.substringAfterLast('/').substringAfterLast('.', "")
            if (ext.isEmpty() || ext.any { it in "*?[]{}$" }) return null
            ext.lowercase()
        }.toSet()
    }

    private fun contains(outer: String, inner: String): Boolean =
        outer == "." || outer == inner || inner.startsWith("$outer/")

    private fun commonAncestor(a: Path, b: Path): Path {
        var p = a
        while (!b.startsWith(p)) p = p.parent
        return p
    }

    private fun relative(base: Path, dir: Path): String =
        base.relativize(dir).toString().replace('\\', '/').ifEmpty { "." }

    /** The root's folder name, or its whole path when another root shares that folder name. */
    private fun names(base: Path, roots: List<String>): List<String> {
        val short = roots.map { if (it == ".") base.fileName?.toString() ?: "project" else it.substringAfterLast('/') }
        val clashing = short.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        // The project root's path is "." which is no name: it keeps its folder name, and the nested roots take their paths.
        val named = roots.mapIndexed { i, root -> if (short[i] in clashing && root != ".") root.replace('/', '-') else short[i] }
        return roots.indices.map { i -> if (roots[i] == "." && named.count { it == named[i] } > 1) "${named[i]}-root" else named[i] }
    }
}
