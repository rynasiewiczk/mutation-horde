package pl.rynasiewicz.mutationtesting.wizard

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
                out += Line(Mark.WARNING, "${it.prerequisite.description}: ${status(it.status)}. ${it.hint}".trim())
            }
            when (val r = ws.verification) {
                is WizardVerification.Result.Skipped -> out += Line(Mark.WARNING, "Not verified: ${r.reason}")
                is WizardVerification.Result.Checked -> {
                    val (notRun, ran) = r.steps.partition { !it.ok && it.message.startsWith("not run") }
                    ran.forEach { out += step(it) }
                    if (notRun.isNotEmpty()) out += Line(Mark.SKIPPED, "The remaining checks did not run")
                }
            }
            return out
        }

        private fun status(s: PrerequisiteCheck.Status) = when (s) {
            PrerequisiteCheck.Status.OK -> "found"
            PrerequisiteCheck.Status.MISSING -> "not found"
            PrerequisiteCheck.Status.TOO_OLD -> "version too old"
            PrerequisiteCheck.Status.WILL_RUN_IN_SETUP -> "will be created on first run"
        }

        private fun step(s: WizardVerification.Step): Line = when (s.name) {
            WizardVerification.SETUP -> if (s.ok) ok("Dependencies installed") else failed("Installing dependencies failed")
            WizardVerification.PREPARE -> if (s.ok) ok("Adapter built") else failed("Building the adapter failed")
            WizardVerification.DESCRIBE -> if (s.ok) ok("Adapter responds: ${s.message}") else failed("The adapter did not respond correctly")
            WizardVerification.TARGETS -> when {
                s.ok -> ok("${s.message.substringBefore(" targets")} source files can be mutated")
                s.message.startsWith("0 targets") -> failed("No source files found; check sources.include in the configuration")
                else -> failed("Listing source files failed")
            }
            WizardVerification.SAMPLE -> {
                val ratio = s.message.substringBefore(" ")
                val (paired, total) = ratio.substringBefore("/") to ratio.substringAfter("/")
                if (s.ok) ok("$paired of $total have a matching test") else failed("No source file has a matching test; check the test naming settings")
            }
            else -> if (s.ok) ok(s.name) else failed("${s.name} failed")
        }

        private fun ok(t: String) = Line(Mark.OK, t)
        private fun failed(t: String) = Line(Mark.FAILED, t)
    }
}
