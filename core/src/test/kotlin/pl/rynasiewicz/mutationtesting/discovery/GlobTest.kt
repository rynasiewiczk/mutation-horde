package pl.rynasiewicz.mutationtesting.discovery

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GlobTest {
    @Test
    fun `double star matches zero or more directories`() {
        assertTrue(Glob.matches("**/*.g.dart", "x.g.dart"))
        assertTrue(Glob.matches("**/*.g.dart", "lib/a/x.g.dart"))
        assertTrue(Glob.matches("**/generated/**", "lib/generated/a.dart"))
        assertTrue(Glob.matches("lib/**/*.dart", "lib/a.dart"))
        assertFalse(Glob.matches("lib/**/*.dart", "test/a.dart"))
    }

    @Test
    fun `a single star stays within one directory`() {
        assertTrue(Glob.matches("lib/*.dart", "lib/a.dart"))
        assertFalse(Glob.matches("lib/*.dart", "lib/a/b.dart"))
    }

    @Test
    fun `question mark, braces and classes match one character or alternative`() {
        assertTrue(Glob.matches("lib/?.dart", "lib/a.dart"))
        assertTrue(Glob.matches("src/**/*.{kt,java}", "src/a/B.java"))
        assertTrue(Glob.matches("lib/[a-c].dart", "lib/b.dart"))
        assertFalse(Glob.matches("lib/[!a-c].dart", "lib/b.dart"))
    }

    @Test
    fun `matching is case-sensitive on every OS`() {
        assertFalse(Glob.matches("lib/foo.dart", "lib/Foo.dart"))
        assertFalse(Glob.matches("**/*.DART", "lib/a.dart"))
    }

    @Test
    fun `the fixed prefix is the path before the first wildcard segment`() {
        assertEquals("lib", Glob.fixedPrefix("lib/**/*.dart"))
        assertEquals("src/test/kotlin", Glob.fixedPrefix("src/test/kotlin/**/*Test.kt"))
        assertEquals("", Glob.fixedPrefix("**/*.dart"))
        assertEquals("lib", Glob.fixedPrefix("lib/foo.dart"))
    }

    @Test
    fun `a directory is worth walking only when a path below it could match`() {
        assertTrue(Glob.couldMatchBelow("lib/**/*.dart", ""))
        assertTrue(Glob.couldMatchBelow("lib/**/*.dart", "lib"))
        assertTrue(Glob.couldMatchBelow("lib/**/*.dart", "lib/a/b"))
        assertFalse(Glob.couldMatchBelow("lib/**/*.dart", "build"))
        assertTrue(Glob.couldMatchBelow("**/*.dart", "build/x"))
        assertTrue(Glob.couldMatchBelow("src/*/kotlin/*.kt", "src/main"))
        assertFalse(Glob.couldMatchBelow("src/*/kotlin/*.kt", "src/main/java"))
        assertFalse(Glob.couldMatchBelow("lib/a.dart", "lib/a.dart"))
    }
}
