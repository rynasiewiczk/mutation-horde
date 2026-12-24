package pl.rynasiewicz.mutationtesting.release

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** Release spec 18: every release section carries the four Adapter contract lines and a Known issues section. */
class ChangelogRulesTest {
    private val complete = """
        ### Added
        - Something.

        ### Adapter contract
        - Protocol: no change
        - Config: no change.
        - Report schema: No change
        - Mutant ids: dart_mutant ids now include the column. Migration: rerun once to take a fresh baseline.

        ### Known issues
        - None.
    """.trimIndent()

    @Test
    fun `a complete section has no problems`() {
        assertEquals(emptyList<String>(), ChangelogRules.problems(complete))
    }

    @Test
    fun `a missing Adapter contract line is named`() {
        val problems = ChangelogRules.problems(complete.replace("- Config: no change.\n", ""))
        assertEquals(listOf("Adapter contract: no \"- Config:\" line"), problems)
    }

    @Test
    fun `a change without a migration is refused`() {
        val problems = ChangelogRules.problems(complete.replace("- Protocol: no change", "- Protocol: version 3"))
        assertEquals(listOf("Adapter contract: \"- Protocol:\" is neither \"no change\" nor a change with \"Migration: ...\""), problems)
    }

    @Test
    fun `a wrapped line keeps its migration`() {
        val wrapped = complete.replace("- Protocol: no change", "- Protocol: version 3.\n  Migration: emit protocolVersion 3.")
        assertEquals(emptyList<String>(), ChangelogRules.problems(wrapped))
    }

    @Test
    fun `missing Adapter contract and Known issues sections are named`() {
        assertEquals(
            listOf("no \"### Adapter contract\" section", "no \"### Known issues\" section, or it is empty"),
            ChangelogRules.problems("### Added\n- Something.\n"),
        )
        assertTrue(ChangelogRules.problems(complete.replace("- None.", "")).single().startsWith("no \"### Known issues\""))
    }

    @Test
    fun `the change-notes header names a beta as a pre-release`() {
        assertEquals("1.0.0", ChangelogRules.header(ReleaseTag.parse("v1.0.0")))
        assertEquals("1.1.0-beta.2 (pre-release)", ChangelogRules.header(ReleaseTag.parse("v1.1.0-beta.2")))
    }

    @Test
    fun `the version sections of CHANGELOG md are split out by header`() {
        val text = "# Changelog\n\n## [Unreleased]\n\n### Added\n- a\n\n## [1.0.0] - 2027-01-01\n\nbody\n\n[Unreleased]: https://x\n"
        assertEquals(mapOf("Unreleased" to "### Added\n- a", "1.0.0" to "body"), ChangelogRules.sections(text))
    }

    @Test
    fun `every released section and a non-empty Unreleased of CHANGELOG md meet the rules`() {
        val sections = ChangelogRules.sections(Files.readString(Path.of("../CHANGELOG.md")))
        assertTrue("Unreleased" in sections, "CHANGELOG.md has no [Unreleased] section")
        // A beta tag renders [Unreleased], so once it holds an entry it must already meet the rules; right after
        // patchChangelog it holds only empty headings and is left alone.
        val unreleasedHasEntries = sections.getValue("Unreleased").lines().any { it.isNotBlank() && !it.startsWith("#") }
        sections.filterKeys { it != "Unreleased" || unreleasedHasEntries }.forEach { (version, body) ->
            assertEquals(emptyList<String>(), ChangelogRules.problems(body), "CHANGELOG.md [$version]")
        }
    }
}
