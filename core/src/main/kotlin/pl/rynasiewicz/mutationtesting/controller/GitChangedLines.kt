package pl.rynasiewicz.mutationtesting.controller

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** One finished git invocation; [stderr] is git's own explanation of a failure. */
data class GitResult(val exitCode: Int, val stdout: String, val stderr: String = "")

/** Runs `git` with [args] in [dir]; a seam so the diff computation is testable without a repository. */
fun interface GitRunner {
    fun run(dir: Path, args: List<String>): GitResult
}

/** Runs the real `git` executable; a git that outlives [TIMEOUT_SECONDS] is killed and reported as exit 124. */
object ProcessGitRunner : GitRunner {
    const val TIMEOUT_SECONDS = 120L
    private const val NOT_FOUND = 127
    private const val TIMED_OUT = 124

    override fun run(dir: Path, args: List<String>): GitResult = try {
        val process = ProcessBuilder(listOf("git") + args).directory(dir.toFile()).start()
        val out = CompletableFuture.supplyAsync { process.inputStream.readBytes().toString(Charsets.UTF_8) }
        val err = CompletableFuture.supplyAsync { process.errorStream.readBytes().toString(Charsets.UTF_8) }
        if (process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            GitResult(process.exitValue(), out.get(), err.get())
        } else {
            process.destroyForcibly()
            GitResult(TIMED_OUT, "", "git did not finish within $TIMEOUT_SECONDS seconds")
        }
    } catch (e: java.io.IOException) {
        GitResult(NOT_FOUND, "", e.message.orEmpty())
    }
}

/** The base ref cannot be turned into a merge-base: missing ref, shallow clone, or no git. The CLI maps it to exit 64. */
class DiffBaseException(message: String) : RuntimeException(message)

/**
 * The lines changed against the merge-base of a base ref and HEAD: committed, staged, unstaged and untracked.
 * Git user config cannot change the parse because every option the parser relies on is passed explicitly:
 * no path prefix, paths relative to the repository root, no textconv, external diff or submodule expansion.
 */
object GitChangedLines {
    private val OPTIONS = listOf("-c", "core.quotePath=false")

    /** Every diff option a user's git config could otherwise change; the parser reads none of its input without them. */
    val DIFF_FLAGS = listOf(
        "--find-renames", "--no-ext-diff", "--no-textconv", "--no-color", "--no-prefix", "--no-relative", "--submodule=short", "--unified=0",
    )

    private fun failure(what: String, result: GitResult): DiffBaseException =
        DiffBaseException(listOf(what, result.stderr.trim().takeIf { it.isNotEmpty() }).filterNotNull().joinToString(": "))

    fun compute(workspaceRoot: Path, base: String, git: GitRunner = ProcessGitRunner): ChangedLines {
        if (base.isBlank() || base.startsWith("-")) throw DiffBaseException("'$base' is not a base ref")
        val top = git.run(workspaceRoot, OPTIONS + listOf("rev-parse", "--show-toplevel"))
        if (top.exitCode != 0) throw failure("not inside a git work tree (or git is not installed)", top)
        val repoRoot = Path.of(top.stdout.trim())
        val verified = git.run(workspaceRoot, OPTIONS + listOf("rev-parse", "--verify", "--quiet", "--end-of-options", "$base^{commit}"))
        val baseCommit = verified.stdout.trim()
        if (verified.exitCode != 0 || baseCommit.isEmpty()) {
            throw failure("base ref '$base' does not exist here; in a shallow clone fetch it first (e.g. git fetch --unshallow or --depth)", verified)
        }
        val merge = git.run(workspaceRoot, OPTIONS + listOf("merge-base", baseCommit, "HEAD"))
        val mergeBase = merge.stdout.trim()
        if (merge.exitCode != 0 || mergeBase.isEmpty()) {
            throw failure("no merge-base between '$base' and HEAD (shallow clone or unrelated histories); fetch more history", merge)
        }
        val diff = git.run(workspaceRoot, OPTIONS + listOf("diff") + DIFF_FLAGS + listOf(mergeBase, "--"))
        if (diff.exitCode != 0) throw failure("git diff against $mergeBase failed (exit ${diff.exitCode})", diff)
        val untracked = git.run(workspaceRoot, OPTIONS + listOf("ls-files", "--others", "--exclude-standard", "--full-name", "-z"))
        if (untracked.exitCode != 0) throw failure("git could not list the untracked files (exit ${untracked.exitCode})", untracked)
        var changed = ChangedLines.parseDiff(diff.stdout)
        for (file in untracked.stdout.split('\u0000').filter { it.isNotEmpty() }) {
            val bytes = runCatching { Files.readAllBytes(repoRoot.resolve(file)) }.getOrNull() ?: continue
            if (bytes.any { it == 0.toByte() }) continue
            changed += ChangedLines.untracked(file, ChangedLines.countLines(bytes.toString(Charsets.UTF_8)))
        }
        return changed.withinWorkspace(repoRoot, workspaceRoot)
    }
}
