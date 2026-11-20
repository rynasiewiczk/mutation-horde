package pl.rynasiewicz.mutationtesting.decoration

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.Location
import pl.rynasiewicz.mutationtesting.controller.Position

class MutantDiffTest {
    private fun loc(l1: Int, c1: Int, l2: Int, c2: Int) = Location(Position(l1, c1), Position(l2, c2))

    @Test
    fun `single line shows the line before and with the replacement`() {
        val src = "a\n  return x > 1;\nb"
        val diff = MutantDiff.of(src, loc(2, 10, 2, 15), "x >= 1", "x > 1")
        assertEquals(MutantDiff.Changed(listOf("  return x > 1;"), listOf("  return x >= 1;")), diff)
    }

    @Test
    fun `multi line mutant spans every line it covers`() {
        val src = "f(\n  a,\n  b);\nz"
        val diff = MutantDiff.of(src, loc(1, 1, 3, 5), "g()", "f( a, b)")
        assertEquals(MutantDiff.Changed(listOf("f(", "  a,", "  b);"), listOf("g();")), diff)
    }

    @Test
    fun `an empty replacement removes the statement line`() {
        val src = "a;\n  foo();\nb;"
        val diff = MutantDiff.of(src, loc(2, 3, 2, 10), "", "foo();")
        assertEquals(MutantDiff.Changed(listOf("  foo();"), emptyList()), diff)
        assertEquals("-   foo();", (diff as MutantDiff.Changed).text())
    }

    @Test
    fun `a null replacement is a removal too`() {
        val diff = MutantDiff.of("x = 1;\nfoo();", loc(2, 1, 2, 7), null, "foo();")
        assertEquals(MutantDiff.Changed(listOf("foo();"), emptyList()), diff)
    }

    @Test
    fun `source that no longer holds the mutated code is reported not diffed`() {
        assertEquals(MutantDiff.SourceChanged, MutantDiff.of("return y > 2;", loc(1, 8, 1, 13), "y >= 2", "x > 1"))
        assertEquals(MutantDiff.SourceChanged, MutantDiff.of("one line", loc(5, 1, 5, 3), "z", "ab"))
    }

    @Test
    fun `crlf source diffs like lf source`() {
        val diff = MutantDiff.of("a\r\nx > 1;\r\n", loc(2, 1, 2, 6), "x < 1", "x > 1")
        assertEquals(MutantDiff.Changed(listOf("x > 1;"), listOf("x < 1;")), diff)
    }
}
