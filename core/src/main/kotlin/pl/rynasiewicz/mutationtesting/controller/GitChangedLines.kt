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

/**
 * Runs the real `git` executable; a git that outlives [TIMEOUT_SECONDS] is killed and reported as exit 124, and one
 * running when [isCancelled] turns true is killed and reported as exit 130, so Stop returns without waiting for git.
 * [executable] is the command line git is started with, a parameter only so a test can substitute a slow process;
 * [start] likewise lets a test substitute the process itself. A killed git is waited for before [run] returns.
 */
class ProcessGitRunner(
    private val isCancelled: () -> Boolean = { false },
    private val executable: List<String> = listOf("git"),
    private val start: (List<String>, Path) -> Process = { command, dir -> ProcessBuilder(command).directory(dir.toFile()).start() },
) : GitRunner {
    override fun run(dir: Path, args: List<String>): GitResult = try {
        val process = start(executable + args, dir)
        val out = CompletableFuture.supplyAsync { process.inputStream.readBytes().toString(Charsets.UTF_8) }
        val err = CompletableFuture.supplyAsync { process.errorStream.readBytes().toString(Charsets.UTF_8) }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS)
        var result: GitResult? = null
        while (result == null) {
            result = when {
                process.waitFor(POLL_MILLIS, TimeUnit.MILLISECONDS) -> GitResult(process.exitValue(), out.get(), err.get())
                isCancelled() -> GitResult(CANCELLED, "", "git was cancelled")
                System.nanoTime() >= deadline -> GitResult(TIMED_OUT, "", "git did not finish within $TIMEOUT_SECONDS seconds")
                else -> null
            }
        }
        if (process.isAlive) {
            // Wait for the kill to land: on Windows a process that has not exited still holds its working directory.
            process.destroyForcibly().waitFor(KILL_WAIT_SECONDS, TimeUnit.SECONDS)
        }
        result
    } catch (e: java.io.IOException) {
        GitResult(NOT_FOUND, "", e.message.orEmpty())
    }

    companion object {
        const val TIMEOUT_SECONDS = 120L
        const val CANCELLED = 130
        private const val POLL_MILLIS = 50L
        private const val KILL_WAIT_SECONDS = 5L
        private const val NOT_FOUND = 127
        private const val TIMED_OUT = 124
    }
}

/** Throws [GitCancelledException] when a step was cancelled, so no later check words a cancel as a git failure. */
private class CancelAware(private val delegate: GitRunner) : GitRunner {
    override fun run(dir: Path, args: List<String>): GitResult {
        val result = delegate.run(dir, args)
        if (result.exitCode == ProcessGitRunner.CANCELLED) throw GitCancelledException()
        return result
    }
}

/** The base ref cannot be turned into a merge-base: missing ref, shallow clone, or no git. The CLI maps it to exit 64. */
class DiffBaseException(message: String) : RuntimeException(message)

/** A git step was cancelled (Stop, or the dialog's Cancel); not a bad base, so it is never reported as one. */
class GitCancelledException : RuntimeException("git was cancelled")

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

    fun compute(workspaceRoot: Path, base: String, runner: GitRunner = ProcessGitRunner()): ChangedLines {
        val git = CancelAware(runner)
        if (base.isBlank() || base.startsWith("-")) throw DiffBaseException("'$base' is not a base ref")
        // The workspace's own position in the repository, as git reports it; no path is compared across two spellings
        // of the same directory (junction, subst drive, symlink, drive-letter case).
        val located = git.run(workspaceRoot, OPTIONS + listOf("rev-parse", "--show-prefix"))
        if (located.exitCode != 0) throw failure("not inside a git work tree (or git is not installed)", located)
        val prefix = located.stdout.trim().replace('\\', '/')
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
        val diff = git.run(workspaceRoot, OPTIONS + listOf("diff") + DIFF_FLAGS + listOf(mergeBase, "--", "."))
        if (diff.exitCode != 0) throw failure("git diff against $mergeBase failed (exit ${diff.exitCode})", diff)
        val untracked = git.run(workspaceRoot, OPTIONS + listOf("ls-files", "--others", "--exclude-standard", "--full-name", "-z"))
        if (untracked.exitCode != 0) throw failure("git could not list the untracked files (exit ${untracked.exitCode})", untracked)
        var changed = ChangedLines.parseDiff(diff.stdout)
        for (file in untracked.stdout.split('\u0000').filter { it.isNotEmpty() }) {
            val inside = ChangedLines.relativeTo(prefix, file) ?: continue
            val bytes = runCatching { Files.readAllBytes(workspaceRoot.resolve(inside)) }.getOrNull() ?: continue
            if (bytes.any { it == 0.toByte() }) continue
            changed += ChangedLines.untracked(file, ChangedLines.countLines(bytes.toString(Charsets.UTF_8)))
        }
        val within = changed.withinPrefix(prefix)
        if (within.isEmpty) checkPrefix(workspaceRoot, prefix, git)
        return ChangedLines(within.files, outsideCount(workspaceRoot, mergeBase, prefix, git), within.touchedOnly, within.deleted)
    }

    /**
     * A workspace prefix that git cannot find in HEAD although the workspace has tracked files is misspelled for git
     * (case, junction), so an empty result there would be a false pass.
     */
    private fun checkPrefix(workspaceRoot: Path, prefix: String, git: GitRunner) {
        if (prefix.isNotEmpty()) {
            val inHead = git.run(workspaceRoot, OPTIONS + listOf("cat-file", "-e", "HEAD:${prefix.trimEnd('/')}"))
            if (inHead.exitCode != 0) {
                val tracked = git.run(workspaceRoot, OPTIONS + listOf("ls-files", "--cached", "-z", "--", "."))
                if (tracked.exitCode == 0 && tracked.stdout.isNotEmpty()) {
                    throw DiffBaseException("the workspace '$prefix' is not a directory in HEAD although git tracks files here; refusing to call that 'nothing changed'")
                }
            }
        }
    }

    /**
     * How many paths git reports changed elsewhere in the repository, for the skip sentences. Every changed path
     * counts, deletions, binaries and renames included, so the count is by name and not by added lines.
     */
    private fun outsideCount(workspaceRoot: Path, mergeBase: String, prefix: String, git: GitRunner): Int {
        val names = git.run(workspaceRoot, OPTIONS + listOf("diff", "--name-only", "-z", "--no-renames", "--no-ext-diff", "--no-textconv", "--no-relative", "--submodule=short", mergeBase, "--"))
        if (names.exitCode != 0) return 0
        return names.stdout.split('\u0000').filter { it.isNotEmpty() && ChangedLines.relativeTo(prefix, it) == null }.size
    }
}
