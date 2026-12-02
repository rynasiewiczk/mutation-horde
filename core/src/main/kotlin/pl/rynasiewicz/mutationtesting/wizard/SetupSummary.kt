package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.wizard.WizardVerification.StepOutcome

/**
 * The user-facing reading of a [PostFinishCheck.Report]: one short sentence per check, no command
 * lines or placeholders. The raw [PostFinishCheck.Report.text] stays available as technical details.
 */
data class SetupSummary(val ok: Boolean, val headline: String, val workspaces: List<Workspace>) {
    enum class Mark { OK, FAILED, SKIPPED, WARNING }
    data class Line(val mark: Mark, val text: String)
    data class Workspace(val name: String, val lines: List<Line>)

    companion object {
        fun of(report: PostFinishCheck.Report): SetupSummary {
            if (report.configErrors.isNotEmpty()) {
                return SetupSummary(false, "The configuration that was written has errors. Open the technical details to see them.", emptyList())
            }
            val headline = if (report.ok) {
                "Mutation testing is ready. Open the Mutation Explorer tool window to start a run."
            } else {
                "The configuration was saved, but some checks need your attention."
            }
            return SetupSummary(report.ok, headline, report.workspaces.map { Workspace(it.name, lines(it)) })
        }

        private fun lines(ws: PostFinishCheck.WorkspaceReport): List<Line> {
            val out = mutableListOf<Line>()
            if (ws.descriptor == null) out += Line(Mark.WARNING, "Custom adapter: prerequisites were not checked")
            ws.prerequisites.filter { it.status != PrerequisiteCheck.Status.OK }.forEach {
                out += Line(Mark.WARNING, PrerequisiteReport.line(null, it))
            }
            when (val r = ws.verification) {
                is WizardVerification.Result.Skipped -> out += Line(Mark.WARNING, "Not verified: ${r.reason}")
                is WizardVerification.Result.Checked -> {
                    val (notRun, ran) = r.steps.partition { it.outcome is StepOutcome.NotRun }
                    ran.forEach { out += step(it) }
                    if (notRun.isNotEmpty()) out += Line(Mark.SKIPPED, "The remaining checks did not run")
                }
            }
            return out
        }

        private fun step(s: WizardVerification.Step): Line {
            val o = s.outcome
            return when (s.name) {
                WizardVerification.SETUP -> if (s.ok) ok("Dependencies installed") else failed("Installing dependencies failed")
                WizardVerification.PREPARE -> if (s.ok) ok("Adapter built") else failed("Building the adapter failed")
                WizardVerification.DESCRIBE ->
                    if (o is StepOutcome.Ok) ok(if (o.detail.isEmpty()) "The adapter declares no describe command" else "Adapter responds: ${o.detail}") else failed("The adapter did not respond correctly")
                WizardVerification.TARGETS -> when {
                    o is StepOutcome.Targets && o.count > 0 -> ok("${o.count} source files can be mutated")
                    o is StepOutcome.Targets -> failed("No source files found; check sources.include in the configuration")
                    else -> failed("Listing source files failed")
                }
                WizardVerification.SAMPLE ->
                    if (o is StepOutcome.Pairing && s.ok) ok("${o.paired} of ${o.total} have a matching test")
                    else failed("No source file has a matching test; check the test naming settings")
                else -> if (s.ok) ok(s.name) else failed("${s.name} failed")
            }
        }

        private fun ok(t: String) = Line(Mark.OK, t)
        private fun failed(t: String) = Line(Mark.FAILED, t)
    }
}
