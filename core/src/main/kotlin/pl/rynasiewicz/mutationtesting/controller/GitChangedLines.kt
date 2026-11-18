package pl.rynasiewicz.mutationtesting.controller

import java.nio.file.Files
import java.nio.file.Path

/** One finished git invocation. */
data class GitResult(val exitCode: Int, val stdout: String)

/** Runs `git` with [args] in [dir]; a seam so the diff computation is testable without a repository. */
fun interface GitRunner {
    fun run(dir: Path, args: List<String>): GitResult
}

/** Runs the real `git` executable. */
object ProcessGitRunner : GitRunner {
    override fun run(dir: Path, args: List<String>): GitResult = try {
        val process = ProcessBuilder(listOf("git") + args).directory(dir.toFile()).redirectErrorStream(false)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val out = process.inputStream.readBytes().toString(Charsets.UTF_8)
        GitResult(process.waitFor(), out)
    } catch (e: java.io.IOException) {
        GitResult(127, "")
    }
}

/** The base ref cannot be turned into a merge-base: missing ref, shallow clone, or no git. The CLI maps it to exit 64. */
class DiffBaseException(message: String) : RuntimeException(message)

/**
 * The lines changed against the merge-base of a base ref and HEAD: committed, staged, unstaged and untracked.
 * Git user config cannot change the parse because every option the parser relies on is passed explicitly.
 */
object GitChangedLines {
    private val OPTIONS = listOf("-c", "core.quotePath=false")

    fun compute(workspaceRoot: Path, base: String, git: GitRunner = ProcessGitRunner): ChangedLines {
        val top = git.run(workspaceRoot, OPTIONS + listOf("rev-parse", "--show-toplevel"))
        if (top.exitCode != 0) throw DiffBaseException("not inside a git work tree (or git is not installed)")
        val repoRoot = Path.of(top.stdout.trim())
        if (git.run(workspaceRoot, OPTIONS + listOf("rev-parse", "--verify", "--quiet", "$base^{commit}")).exitCode != 0) {
            throw DiffBaseException("base ref '$base' does not exist here; in a shallow clone fetch it first (e.g. git fetch --unshallow or --depth)")
        }
        val merge = git.run(workspaceRoot, OPTIONS + listOf("merge-base", base, "HEAD"))
        val mergeBase = merge.stdout.trim()
        if (merge.exitCode != 0 || mergeBase.isEmpty()) {
            throw DiffBaseException("no merge-base between '$base' and HEAD (shallow clone or unrelated histories); fetch more history")
        }
        val diff = git.run(workspaceRoot, OPTIONS + listOf("diff", "--find-renames", "--no-ext-diff", "--no-color", "--unified=0", mergeBase))
        if (diff.exitCode != 0) throw DiffBaseException("git diff against $mergeBase failed (exit ${diff.exitCode})")
        val untracked = git.run(workspaceRoot, OPTIONS + listOf("ls-files", "--others", "--exclude-standard", "--full-name"))
        var changed = ChangedLines.parseDiff(diff.stdout)
        if (untracked.exitCode == 0) {
            for (file in untracked.stdout.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
                val bytes = runCatching { Files.readAllBytes(repoRoot.resolve(file)) }.getOrNull() ?: continue
                if (bytes.any { it == 0.toByte() }) continue
                changed += ChangedLines.untracked(file, ChangedLines.countLines(bytes.toString(Charsets.UTF_8)))
            }
        }
        return changed.withinWorkspace(repoRoot, workspaceRoot)
    }
}
