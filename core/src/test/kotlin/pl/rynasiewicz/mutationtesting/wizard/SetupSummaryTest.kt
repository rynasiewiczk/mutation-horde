package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.wizard.SetupSummary.Mark
import pl.rynasiewicz.mutationtesting.wizard.WizardVerification.Step
import pl.rynasiewicz.mutationtesting.wizard.WizardVerification.StepOutcome

class SetupSummaryTest {
    private val bundled = AdapterDescriptors.bundled().first()

    private fun ws(vararg steps: Step) =
        PostFinishCheck.WorkspaceReport("CalenDiary", bundled, emptyList(), emptyList(), WizardVerification.Result.Checked(steps.toList()))

    private val allOk = ws(
        Step(WizardVerification.SETUP, StepOutcome.Ok(), "dotnet tool restore"),
        Step(WizardVerification.PREPARE, StepOutcome.Ok(), "dotnet build \${workspaceRoot}/x.csproj -c Release"),
        Step(WizardVerification.DESCRIBE, StepOutcome.Ok("stryker-net 1.0.0 (dotnet-stryker 5.0.0)"), "reworded"),
        Step(WizardVerification.TARGETS, StepOutcome.Targets(120), "reworded"),
        Step(WizardVerification.SAMPLE, StepOutcome.Pairing(95, 120, listOf("a.cs")), "reworded"),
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
            Step(WizardVerification.PREPARE, StepOutcome.Failed("dotnet build exited with 1"), "reworded"),
            Step(WizardVerification.DESCRIBE, StepOutcome.NotRun("prepare"), "reworded"),
            Step(WizardVerification.TARGETS, StepOutcome.NotRun("prepare"), "reworded"),
        )

        val summary = SetupSummary.of(PostFinishCheck.Report(emptyList(), listOf(failed)))

        assertFalse(summary.ok)
        assertEquals(
            listOf(Mark.FAILED to "Building the adapter failed", Mark.SKIPPED to "The remaining checks did not run"),
            summary.workspaces.single().lines.map { it.mark to it.text },
        )
    }

    @Test
    fun `no source file paired reads as failed, and rewording a message changes no summary`() {
        val lines = SetupSummary.of(PostFinishCheck.Report(emptyList(), listOf(ws(Step(WizardVerification.SAMPLE, StepOutcome.Pairing(0, 3, listOf("a", "b", "c")), "x")))))
            .workspaces.single().lines
        assertEquals(listOf(Mark.FAILED to "No source file has a matching test; check the test naming settings"), lines.map { it.mark to it.text })
        val failedTargets = SetupSummary.of(PostFinishCheck.Report(emptyList(), listOf(ws(Step(WizardVerification.TARGETS, StepOutcome.Failed("boom"), "0 targets")))))
            .workspaces.single().lines.single()
        assertEquals("Listing source files failed", failedTargets.text)
    }

    @Test
    fun `a workspace with no describe command and a 0 of 0 sample read as plain sentences`() {
        val lines = SetupSummary.of(
            PostFinishCheck.Report(
                emptyList(),
                listOf(
                    ws(
                        Step(WizardVerification.DESCRIBE, StepOutcome.Ok(), "the adapter declares no describe command"),
                        Step(WizardVerification.SAMPLE, StepOutcome.Pairing(0, 0, emptyList()), "x"),
                    ),
                ),
            ),
        ).workspaces.single().lines

        assertEquals(Mark.OK to "The adapter declares no describe command", lines.first().let { it.mark to it.text })
        assertEquals(Mark.OK, lines.last().mark)
    }

    @Test
    fun `zero targets points at sources include`() {
        val line = SetupSummary.of(PostFinishCheck.Report(emptyList(), listOf(ws(Step(WizardVerification.TARGETS, StepOutcome.Targets(0), "reworded")))))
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
        val statuses = listOf(PrerequisiteCheck.Status.TOO_OLD, PrerequisiteCheck.Status.MISSING, PrerequisiteCheck.Status.WILL_RUN_IN_SETUP)
        statuses.forEach { status ->
            val words = PrerequisiteGuide.statusLabel(status, null, (prereq as? Prerequisite.Tool)?.minVersion)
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
        val failed = ws(Step(WizardVerification.PREPARE, StepOutcome.Failed("exited with 1"), "dotnet build \${workspaceRoot}/x.csproj exited with 1"))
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
