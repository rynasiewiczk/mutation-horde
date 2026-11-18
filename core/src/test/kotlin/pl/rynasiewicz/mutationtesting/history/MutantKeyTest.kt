package pl.rynasiewicz.mutationtesting.history

import com.fasterxml.jackson.databind.node.JsonNodeFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.FileMutant
import pl.rynasiewicz.mutationtesting.controller.Location
import pl.rynasiewicz.mutationtesting.controller.MutantResult
import pl.rynasiewicz.mutationtesting.controller.MutantStatus
import pl.rynasiewicz.mutationtesting.controller.Position

class MutantKeyTest {
    private fun mutant(id: String, line: Int, col: Int = 1, mutator: String = "m", replacement: String? = "r", file: String = "a.dart") =
        FileMutant(
            file,
            MutantResult(
                id, mutator, replacement, MutantStatus.Survived,
                Location(Position(line, col), Position(line, col + 1)), JsonNodeFactory.instance.objectNode(),
            ),
        )

    private fun keys(source: String?, vararg mutants: FileMutant, stableIds: Boolean = false) =
        MutantKeys.compute(mutants.toList(), source?.let { mapOf("a.dart" to it) } ?: emptyMap(), stableIds).map { it.key }

    @Test
    fun `inserting lines above keeps the key`() {
        val before = keys("int a;\nx = 1;\n", mutant("1", 2))
        val after = keys("int a;\nint b;\nint c;\nx = 1;\n", mutant("1", 4))
        assertEquals(before, after)
    }

    @Test
    fun `editing the mutated line gives a new key`() {
        assertNotEquals(keys("x = 1;\n", mutant("1", 1)), keys("x = 2;\n", mutant("1", 1)))
    }

    @Test
    fun `identical mutants on one line differ by ordinal`() {
        val k = keys("a || b || c\n", mutant("1", 1, 3), mutant("2", 1, 8))
        assertEquals(2, k.toSet().size)
    }

    @Test
    fun `a shuffled report order gives the same key per mutant`() {
        val src = "a || b || c\nx = 1;\na || b || c\n"
        val ms = listOf(mutant("1", 1, 3), mutant("2", 1, 8), mutant("3", 3, 3), mutant("4", 2, 1))
        val byId = ms.map { it.mutant.id }.zip(keys(src, *ms.toTypedArray())).toMap()
        val shuffled = listOf(ms[3], ms[1], ms[2], ms[0])
        val after = shuffled.map { it.mutant.id }.zip(keys(src, *shuffled.toTypedArray())).toMap()
        assertEquals(byId, after)
    }

    @Test
    fun `identical-line duplicates at one position keep distinct ordinals`() {
        val k = keys("a || b\n", mutant("1", 1, 3), mutant("2", 1, 3))
        assertEquals(2, k.toSet().size)
    }

    @Test
    fun `identical lines at two positions differ`() {
        val k = keys("return null;\nfoo;\nreturn null;\n", mutant("1", 1), mutant("2", 3))
        assertEquals(2, k.toSet().size)
    }

    @Test
    fun `whitespace-only change to the line keeps the key`() {
        assertEquals(keys("x = 1;\n", mutant("1", 1)), keys("    x = 1;  \n", mutant("1", 1)))
    }

    @Test
    fun `internal spacing change gives a new key`() {
        assertNotEquals(keys("x = 1;\n", mutant("1", 1)), keys("x  =  1;\n", mutant("1", 1)))
    }

    @Test
    fun `stable ids are used verbatim`() {
        val r = MutantKeys.compute(listOf(mutant("abc", 1)), emptyMap(), stableIds = true)
        assertEquals("id:abc", r.single().key)
        assertTrue(r.single().stable)
    }

    @Test
    fun `a PIT-shaped mutant without stableIds keeps its key when the report id and lines above change`() {
        val before = keys("class A {\n  int f() {\n    return a + b;\n  }\n}\n", mutant("pit-hash-1", 3, 14, "MATH"))
        val after = keys("class A {\n  int g;\n  int f() {\n    int t = 0;\n    return a + b;\n  }\n}\n", mutant("pit-hash-2", 5, 14, "MATH"))
        assertEquals(before, after)
    }

    @Test
    fun `CRLF and LF sources give the same key`() {
        assertEquals(keys("a;\nx = 1;\n", mutant("1", 2)), keys("a;\r\nx = 1;\r\n", mutant("1", 2)))
    }

    @Test
    fun `missing source falls back to location and is unstable`() {
        val r = MutantKeys.compute(listOf(mutant("1", 4, 7)), emptyMap(), stableIds = false).single()
        assertFalse(r.stable)
        assertTrue(r.key.startsWith("${MutantKeys.VERSION}:at:a.dart:4:7"), r.key)
    }

    @Test
    fun `line outside the source is unstable`() {
        assertFalse(MutantKeys.compute(listOf(mutant("1", 9)), mapOf("a.dart" to "x;\n"), false).single().stable)
    }

    @Test
    fun `composite key carries the version prefix and a 16 hex hash`() {
        val r = MutantKeys.compute(listOf(mutant("1", 1)), mapOf("a.dart" to "x = 1;\n"), false).single()
        assertTrue(r.stable)
        val parts = r.key.split('|')
        assertEquals(listOf("v2:a.dart", "m", "r"), parts.take(3))
        assertEquals(16, parts[3].length)
        assertTrue(parts[3].all { it in "0123456789abcdef" }, r.key)
        assertEquals("0", parts[4])
    }
}
