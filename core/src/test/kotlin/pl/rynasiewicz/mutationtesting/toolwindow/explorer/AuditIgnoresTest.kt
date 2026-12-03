package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.controller.AuditVerdict
import pl.rynasiewicz.mutationtesting.controller.AuditVerdict.inconclusive
import pl.rynasiewicz.mutationtesting.controller.AuditVerdict.noLongerNeeded
import pl.rynasiewicz.mutationtesting.controller.AuditVerdict.stillNeeded
import pl.rynasiewicz.mutationtesting.controller.AuditVerdict.uncovered

class AuditIgnoresTest {
    private fun m(verdict: AuditVerdict, ignore: String? = "lib/a.dart:3", file: String = "lib/a.dart", line: Int = 4) =
        AuditIgnores.Audited(ignore, file, line, verdict)

    @Test
    fun `one survivor among killed mutants keeps the ignore needed`() {
        val byIgnore = AuditIgnores.perIgnore(listOf(m(noLongerNeeded), m(stillNeeded), m(noLongerNeeded), m(noLongerNeeded)))
        assertEquals(mapOf("lib/a.dart:3" to stillNeeded), byIgnore.mapValues { it.value.verdict })
    }

    @Test
    fun `only uncovered and no-longer-needed mutants give uncovered`() {
        assertEquals(uncovered, AuditIgnores.perIgnore(listOf(m(noLongerNeeded), m(uncovered))).values.single().verdict)
    }

    @Test
    fun `the rank is stillNeeded over inconclusive over uncovered over noLongerNeeded`() {
        assertEquals(inconclusive, AuditIgnores.perIgnore(listOf(m(uncovered), m(inconclusive), m(noLongerNeeded))).values.single().verdict)
        assertEquals(stillNeeded, AuditIgnores.perIgnore(listOf(m(inconclusive), m(stillNeeded))).values.single().verdict)
        assertEquals(noLongerNeeded, AuditIgnores.perIgnore(listOf(m(noLongerNeeded), m(noLongerNeeded))).values.single().verdict)
    }

    @Test
    fun `mutants of two ignores on one line stay apart`() {
        val byIgnore = AuditIgnores.perIgnore(listOf(m(noLongerNeeded, ignore = "mutation-ignore.json:path=lib/a.dart"), m(stillNeeded)))
        assertEquals(setOf("mutation-ignore.json:path=lib/a.dart", "lib/a.dart:3"), byIgnore.keys)
    }

    @Test
    fun `a report without auditIgnore is grouped by mutant file and line`() {
        val byIgnore = AuditIgnores.perIgnore(
            listOf(m(noLongerNeeded, ignore = null), m(stillNeeded, ignore = null), m(noLongerNeeded, ignore = null, line = 9)),
        )
        assertEquals(mapOf("lib/a.dart:4" to stillNeeded, "lib/a.dart:9" to noLongerNeeded), byIgnore.mapValues { it.value.verdict })
        assertEquals(9, byIgnore.getValue("lib/a.dart:9").line)
    }
}
