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

    /** Folders never searched: build output, tool caches, adapters the wizard extracted, VCS metadata. */
    private val skippedNames = setOf("build", ".dart_tool", ".git")

    private fun skippedDir(dir: Path): Boolean {
        val name = dir.fileName?.toString() ?: return false
        return name in skippedNames || (name == "adapters" && dir.parent?.fileName?.toString() == ".mutation")
    }

    /**
     * Every directory under [projectRoot] holding a descriptor's marker becomes a proposal; only the
     * one at [mainRoot] (the IDE's main module) is checked. Symlinks are not followed.
     */
    fun detect(projectRoot: Path, descriptors: List<AdapterDescriptor>, mainRoot: Path?): Detected {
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

    /**
     * One message per pair of [workspaces] (name to root) whose roots are equal or nested, naming both
     * workspaces and roots. A confirmed selection must have none.
     */
    fun overlaps(workspaces: List<Pair<String, String>>): List<String> = workspaces.indices.flatMap { i ->
        (i + 1 until workspaces.size).mapNotNull { j ->
            val (aName, aRoot) = workspaces[i]
            val (bName, bRoot) = workspaces[j]
            if (contains(aRoot, bRoot) || contains(bRoot, aRoot)) {
                "Workspaces $aName ($aRoot) and $bName ($bRoot) have overlapping roots"
            } else {
                null
            }
        }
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
        return roots.mapIndexed { i, root -> if (short[i] in clashing) root.replace('/', '-') else short[i] }
    }
}
