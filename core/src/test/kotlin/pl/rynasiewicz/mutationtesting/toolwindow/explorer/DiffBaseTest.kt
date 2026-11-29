package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.GitResult
import pl.rynasiewicz.mutationtesting.controller.GitRunner
import pl.rynasiewicz.mutationtesting.controller.ProcessGitRunner

class DiffBaseTest {
    private class FakeGit(private val answer: (List<String>) -> GitResult) : GitRunner {
        val calls = mutableListOf<List<String>>()
        override fun run(dir: Path, args: List<String>): GitResult = answer(args).also { calls += args }
    }

    @Test
    fun `a blank or option-like base is rejected with a sentence`() {
        assertNotNull(DiffBase.validate(""))
        assertNotNull(DiffBase.validate("   "))
        assertNotNull(DiffBase.validate("--upload-pack=x"))
        assertNotNull(DiffBase.validate("a b"))
        assertNull(DiffBase.validate("origin/main"))
        assertNull(DiffBase.validate("  HEAD~3 "))
    }

    @Test
    fun `the default base is the last used one, else the remote head, else empty`() {
        assertEquals("dev", DiffBase.defaultBase("dev", "origin/main"))
        assertEquals("origin/firebase_storage", DiffBase.defaultBase(null, "origin/firebase_storage"))
        assertEquals("origin/main", DiffBase.defaultBase(" ", "origin/main"))
        assertEquals("", DiffBase.defaultBase(null, null))
    }

    @Test
    fun `the remote head is read from symbolic-ref output`() {
        assertEquals("origin/firebase_storage", DiffBase.fromSymbolicRef("refs/remotes/origin/firebase_storage\n"))
        assertEquals("upstream/feature/x", DiffBase.fromSymbolicRef("refs/remotes/upstream/feature/x"))
        assertNull(DiffBase.fromSymbolicRef(""))
        assertNull(DiffBase.fromSymbolicRef("refs/heads/main"))
    }

    @Test
    fun `recent bases keep the newest first, without duplicates, up to the limit`() {
        assertEquals(listOf("b", "a"), DiffBase.remember(listOf("a", "b"), " b "))
        val many = (1..DiffBase.MAX_RECENTS).map { "r$it" }
        val next = DiffBase.remember(many, "new")
        assertEquals(DiffBase.MAX_RECENTS, next.size)
        assertEquals("new", next.first())
        assertEquals(many, DiffBase.remember(many, " "))
    }

    @Test
    fun `the prompt names what is compared and what is included`() {
        assertEquals("Compare with:", DiffBase.LABEL)
        assertEquals("Mutates lines changed on this branch since it diverged from the base, including uncommitted and untracked changes.", DiffBase.COMMENT)
    }

    @Test
    fun `verification runs rev-parse --verify and names the base on failure`() {
        val ok = FakeGit { GitResult(0, "abc123\n") }
        assertEquals(BaseCheck.Usable, DiffBaseGit(ok).verify(Path.of("."), "origin/main"))
        val args = ok.calls.single()
        assertTrue(args.containsAll(listOf("rev-parse", "--verify")), args.toString())
        assertEquals("origin/main^{commit}", args.last())

        val missing = FakeGit { GitResult(1, "", "fatal: bad") }
        val problem = (DiffBaseGit(missing).verify(Path.of("."), "nope") as BaseCheck.Unusable).problem
        assertTrue("'nope'" in problem, problem)
    }

    @Test
    fun `a cancelled verification is neither usable nor a problem`() {
        val cancelled = FakeGit { GitResult(ProcessGitRunner.CANCELLED, "", "git was cancelled") }
        assertEquals(BaseCheck.Cancelled, DiffBaseGit(cancelled).verify(Path.of("."), "origin/main"))
    }

    @Test
    fun `the remote head and the ref list come from git, a failure gives nothing`() {
        val git = FakeGit { args ->
            when {
                "symbolic-ref" in args -> GitResult(0, "refs/remotes/origin/main\n")
                "for-each-ref" in args -> GitResult(0, "main\norigin/HEAD\norigin/main\nv1\n\n")
                else -> GitResult(1, "")
            }
        }
        assertEquals("origin/main", DiffBaseGit(git).remoteHead(Path.of(".")))
        assertEquals(listOf("main", "origin/main", "v1"), DiffBaseGit(git).refs(Path.of(".")))
        val broken = FakeGit { GitResult(128, "", "fatal: not a git repository") }
        assertNull(DiffBaseGit(broken).remoteHead(Path.of(".")))
        assertEquals(emptyList<String>(), DiffBaseGit(broken).refs(Path.of(".")))
    }
}
