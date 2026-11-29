package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import pl.rynasiewicz.mutationtesting.controller.GitRunner
import pl.rynasiewicz.mutationtesting.controller.ProcessGitRunner
import java.nio.file.Path

/** The base-ref prompt of a Diff run: its wording, validation, default and recents, with no UI in it. */
object DiffBase {
    const val LABEL = "Compare with:"
    const val COMMENT = "Mutates lines changed on this branch since it diverged from the base, including uncommitted and untracked changes."
    const val MAX_RECENTS = 10
    private const val REMOTE_PREFIX = "refs/remotes/"

    /** A sentence saying what is wrong with [text] as a base ref; null when it can be handed to git. */
    fun validate(text: String): String? {
        val base = text.trim()
        return when {
            base.isEmpty() -> "Enter a branch, tag or commit to compare with"
            base.startsWith("-") -> "A base cannot start with '-'"
            base.any(Char::isWhitespace) -> "A base cannot contain spaces"
            else -> null
        }
    }

    /** The last used base, else the remote's default branch, else nothing. */
    fun defaultBase(lastUsed: String?, remoteHead: String?): String =
        lastUsed?.trim()?.takeIf { it.isNotEmpty() } ?: remoteHead?.trim().orEmpty()

    /** `origin/main` from the output of `git symbolic-ref refs/remotes/origin/HEAD`; null when it names no remote branch. */
    fun fromSymbolicRef(output: String): String? =
        output.trim().takeIf { it.startsWith(REMOTE_PREFIX) }?.removePrefix(REMOTE_PREFIX)?.takeIf { it.isNotEmpty() }

    /** [recents] with [base] moved to the front, capped at [MAX_RECENTS]; unchanged for a blank base. */
    fun remember(recents: List<String>, base: String): List<String> {
        val chosen = base.trim().takeIf { it.isNotEmpty() } ?: return recents
        return (listOf(chosen) + recents.filter { it != chosen }).take(MAX_RECENTS)
    }
}

/** What checking a base ref came to: usable, unusable with the reason, or cancelled by the user (no verdict, no error). */
sealed interface BaseCheck {
    data object Usable : BaseCheck

    data class Unusable(val problem: String) : BaseCheck

    data object Cancelled : BaseCheck
}

/** The git questions the base prompt asks, through the same seam the diff computation uses. */
class DiffBaseGit(private val git: GitRunner) {
    private val options = listOf("-c", "core.quotePath=false")

    /** Whether `git rev-parse --verify` accepts [base] as a commit; a cancelled git is [BaseCheck.Cancelled], never a problem. */
    fun verify(dir: Path, base: String): BaseCheck {
        val result = git.run(dir, options + listOf("rev-parse", "--verify", "--quiet", "--end-of-options", "${base.trim()}^{commit}"))
        if (result.exitCode == ProcessGitRunner.CANCELLED) return BaseCheck.Cancelled
        if (result.exitCode == 0 && result.stdout.isNotBlank()) return BaseCheck.Usable
        return BaseCheck.Unusable(listOfNotNull("'${base.trim()}' is not a commit in this repository", result.stderr.trim().takeIf { it.isNotEmpty() }).joinToString(": "))
    }

    /** The remote's default branch as `origin/main`; null when git cannot tell. */
    fun remoteHead(dir: Path): String? {
        val result = git.run(dir, options + listOf("symbolic-ref", "--quiet", "refs/remotes/origin/HEAD"))
        return if (result.exitCode == 0) DiffBase.fromSymbolicRef(result.stdout) else null
    }

    /** Branches and tags to complete from; empty when git fails. */
    fun refs(dir: Path): List<String> {
        val result = git.run(dir, options + listOf("for-each-ref", "--format=%(refname:short)", "refs/heads", "refs/remotes", "refs/tags"))
        if (result.exitCode != 0) return emptyList()
        return result.stdout.lines().map(String::trim).filter { it.isNotEmpty() && it != "HEAD" && !it.endsWith("/HEAD") }
    }
}
