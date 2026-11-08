package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.wizard.SetupSummary.Mark
import pl.rynasiewicz.mutationtesting.wizard.WizardVerification.Step

class SetupSummaryTest {
    private val bundled = AdapterDescriptors.bundled().first()

    private fun ws(vararg steps: Step) =
        PostFinishCheck.WorkspaceReport("CalenDiary", bundled, emptyList(), emptyList(), WizardVerification.Result.Checked(steps.toList()))

    private val allOk = ws(
        Step(WizardVerification.SETUP, true, "dotnet tool restore"),
        Step(WizardVerification.PREPARE, true, "dotnet build \${workspaceRoot}/x.csproj -c Release"),
        Step(WizardVerification.DESCRIBE, true, "stryker-net 1.0.0 (dotnet-stryker 5.0.0)"),
        Step(WizardVerification.TARGETS, true, "120 targets"),
        Step(WizardVerification.SAMPLE, true, "95/120 source files in scope have a related test (naming only); without one:\n  a.cs"),
    )

    @Test
    fun `a passing workspace reads as plain sentences without commands or placeholders`() {
        val lines = SetupSummary.of(PostFinishCheck.Report(emptyList(), listOf(allOk))).workspaces.single().lines

        assertEquals(
            listOf(
                Mark.OK to "Dependencies installed",
                Mark.OK to "Adapter built",
                Mark.OK to "Adapter responds: stryker-net 1.0.0 (dotnet-stryker 5.0.0)",
                Mark.OK to "120 source files can be mutated",
                Mark.OK to "95 of 120 have a matching test",
            ),
            lines.map { it.mark to it.text },
        )
        assertFalse(lines.any { "\${" in it.text || "dotnet build" in it.text })
    }

    @Test
    fun `a failed step is named, and the steps it stopped collapse into one line`() {
        val failed = ws(
            Step(WizardVerification.PREPARE, false, "dotnet build exited with 1:\nerror CS0001"),
            Step(WizardVerification.DESCRIBE, false, "not run: prepare failed"),
            Step(WizardVerification.TARGETS, false, "not run: prepare failed"),
        )

        val summary = SetupSummary.of(PostFinishCheck.Report(emptyList(), listOf(failed)))

        assertFalse(summary.ok)
        assertEquals(
            listOf(Mark.FAILED to "Building the adapter failed", Mark.SKIPPED to "The remaining checks did not run"),
            summary.workspaces.single().lines.map { it.mark to it.text },
        )
    }

    @Test
    fun `zero targets points at sources include`() {
        val line = SetupSummary.of(PostFinishCheck.Report(emptyList(), listOf(ws(Step(WizardVerification.TARGETS, false, "0 targets; check sources.include: lib/**")))))
            .workspaces.single().lines.single()

        assertEquals(Mark.FAILED, line.mark)
        assertTrue("sources.include" in line.text, line.text)
    }

    @Test
    fun `a skipped verification and config errors read as attention items`() {
        val skipped = PostFinishCheck.WorkspaceReport("A", bundled, emptyList(), emptyList(), WizardVerification.Result.Skipped("trust the project"))
        assertEquals(Mark.WARNING to "Not verified: trust the project", SetupSummary.of(PostFinishCheck.Report(emptyList(), listOf(skipped))).workspaces.single().lines.single().let { it.mark to it.text })

        val broken = SetupSummary.of(PostFinishCheck.Report(listOf("bad"), emptyList()))
        assertFalse(broken.ok)
        assertTrue("configuration" in broken.headline, broken.headline)
    }

    @Test
    fun `the headline says ready only when everything passed`() {
        assertTrue("ready" in SetupSummary.of(PostFinishCheck.Report(emptyList(), listOf(allOk))).headline)
        assertFalse("ready" in SetupSummary.of(PostFinishCheck.Report(listOf("x"), emptyList())).headline)
    }
    @Test
    fun `non-OK prerequisites read as words, never the enum name`() {
        val prereq = AdapterDescriptors.bundled().first { it.prerequisites.isNotEmpty() }.prerequisites.first()
        val expected = mapOf(
            PrerequisiteCheck.Status.TOO_OLD to "version too old",
            PrerequisiteCheck.Status.MISSING to "not found",
            PrerequisiteCheck.Status.WILL_RUN_IN_SETUP to "will be created on first run",
        )
        expected.forEach { (status, words) ->
            val report = PostFinishCheck.WorkspaceReport(
                "A", bundled, listOf(PrerequisiteCheck.Result(prereq, status, "")), emptyList(),
                WizardVerification.Result.Checked(emptyList()),
            )
            val line = SetupSummary.of(PostFinishCheck.Report(emptyList(), listOf(report))).workspaces.single().lines.single()
            assertEquals(Mark.WARNING, line.mark)
            assertTrue(words in line.text, line.text)
            assertFalse(status.name in line.text, line.text)
        }
    }

    @Test
    fun `a custom-adapter workspace gets exactly one prerequisites-not-checked warning`() {
        val custom = PostFinishCheck.WorkspaceReport("C", null, emptyList(), emptyList(), WizardVerification.Result.Checked(emptyList()))
        val lines = SetupSummary.of(PostFinishCheck.Report(emptyList(), listOf(custom))).workspaces.single().lines

        assertEquals(1, lines.count { "prerequisites were not checked" in it.text })
        assertEquals(Mark.WARNING, lines.single().mark)
    }

    @Test
    fun `the headline never carries a placeholder or a command line`() {
        val failed = ws(Step(WizardVerification.PREPARE, false, "dotnet build \${workspaceRoot}/x.csproj exited with 1"))
        listOf(
            PostFinishCheck.Report(emptyList(), listOf(allOk)),
            PostFinishCheck.Report(emptyList(), listOf(failed)),
            PostFinishCheck.Report(listOf("\${workspaceRoot} unresolved in dotnet build"), emptyList()),
        ).map { SetupSummary.of(it).headline }.forEach { h ->
            assertFalse("\${" in h, h)
            assertFalse("dotnet" in h, h)
        }
    }
}
