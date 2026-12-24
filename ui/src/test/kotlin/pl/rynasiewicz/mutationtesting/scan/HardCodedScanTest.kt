package pl.rynasiewicz.mutationtesting.scan

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** No path, command, number, pattern or template is a literal in controller code; the config supplies them. */
class HardCodedScanTest {
    /** The plugin is two source roots: the headless packages in core and the IDE-bound files in ui. */
    private val roots = listOf(
        Path.of("../core/src/main/kotlin/pl/rynasiewicz/mutationtesting"),
        Path.of("src/main/kotlin/pl/rynasiewicz/mutationtesting"),
    )

    private fun owner(file: String): Path = roots.first { Files.exists(it.resolve(file)) }

    private fun scanTree() = roots.flatMap { HardCodedScan.scanTree(it, scanned) }

    private fun allFiles() = roots.flatMap { root -> Files.walk(root).use { it.filter(Files::isRegularFile).toList() } }

    /** Every package of the plugin. */
    private val scanned = listOf("config", "controller", "protocol", "report", "history", "discovery", "run", "runconfig", "console", "toolwindow", "decoration", "wizard", "release")

    /** Each allowed literal, by file and value, with the reason it is not configuration. */
    private val allowList = mapOf(
        ("release/PluginVersion.kt" to "\"\"\"(\\d+)\\.(\\d+)\\.(\\d+)(?:-([0-9A-Za-z]+(?:\\.[0-9A-Za-z]+)*))?\"\"\"") to "the SemVer grammar x.y.z[-pre]; a format, not workspace configuration",
        ("config/ConfigJson.kt" to "\"/schema/workspace-defaults.json\"") to "bundled classpath resource holding the built-in defaults, not a workspace path",
        ("config/ConfigSchema.kt" to "\"/schema/mutation-controller.schema.json\"") to "bundled config schema resource",
        ("protocol/ProtocolSchema.kt" to "\"/schema/mutation-controller-protocol.schema.json\"") to "bundled protocol schema resource",
        ("protocol/ProtocolSchema.kt" to "\"schema/mutation-testing-report-schema.json\"") to "bundled pinned Stryker report schema resource",
        ("config/ConfigOverviewView.kt" to "2") to "a double click opens a value's source; Swing click count",
        ("config/ConfigDisplay.kt" to "\"(?<=[a-z0-9])(?=[A-Z])\"") to "splits a camelCase key into words for display; text handling, not configuration",
        ("config/ConfigDisplay.kt" to "120") to "longest one-line text shown before a View link; display width, not configuration",
        ("config/ConfigOverview.kt" to "\"^/workspaces/(\\\\d+)(/.*)\$\"") to "reads the workspace index of a merged-config pointer; the pointer syntax of the config, not configuration",
        ("controller/CommandRunner.kt" to "10") to "how many trailing stderr lines a failed capture keeps; plumbing, no effect on results",
        ("run/ExecutionPolicy.kt" to "\"Mutation runs and test discovery stay off until you trust this project\"") to "user-facing Explorer headline, not configuration",
        ("run/ExecutionPolicy.kt" to "\"\"\"\\\$\\{(workspaceRoot|adapterDir|projectRoot|configDir)}|^\\.{1,2}[/\\\\]\"\"\"") to "recognises a probe program found through the checked-out repo; command syntax, not configuration",
        ("release/DocsLinks.kt" to "\"https://github.com/rynasiewiczk/mutation-horde\"") to "the repository the docs links point at; a documentation URL, not a workspace path",
        ("release/DocsLinks.kt" to "\"\$REPOSITORY/blob/\$TAG/README.md\"") to "the Learn more link template, pinned to the release tag (release spec 20); a documentation URL",
        ("release/DocsLinks.kt" to "\"\$REPOSITORY/blob/\$TAG/docs/adapter-authoring.md\"") to "the authoring-guide link template, pinned to the release tag (release spec 20); a documentation URL",
        ("release/PluginVersion.kt" to "\"\"\"beta\\.\\d+\"\"\"") to "the only pre-release a release tag may carry, vX.Y.Z-beta.N; a tag format, not workspace configuration",
        ("controller/CommandRunner.kt" to "50") to "poll interval of the run loop in ms; plumbing, no effect on results",
        ("controller/CommandRunner.kt" to "8192") to "stream read buffer size; plumbing, no effect on results",
        ("controller/ProcessTree.kt" to "3") to "seconds a killed process tree gets before a forced kill; plumbing, no effect on results",
        ("controller/ProcessTree.kt" to "50") to "poll interval while a killed tree winds down, in ms; plumbing, no effect on results",
        ("controller/ProcessTree.kt" to "5") to "forcible kill passes before a respawning tree is given up on; plumbing, no effect on results",
        ("controller/CommandRunner.kt" to "5") to "seconds output readers may run on after their process ended; plumbing, no effect on results",
        ("config/NamingPattern.kt" to "\"/presets/naming.json\"") to "bundled index of the shipped naming preset resources",
        ("console/MutantUrl.kt" to "\"\"\"^(.*):(\\d+):(\\d+)\$\"\"\"") to "reads the line:column suffix of the controller's own mutant:// location hint; protocol syntax, not configuration",
        ("toolwindow/explorer/ExplorerPanel.kt" to "2") to "UI padding in px; layout only, no effect on results",
        ("toolwindow/explorer/ExplorerPanel.kt" to "4") to "UI padding in px; layout only, no effect on results",
        ("toolwindow/explorer/ExplorerPanel.kt" to "8") to "UI padding in px; layout only, no effect on results",
        ("toolwindow/explorer/ExplorerPanel.kt" to "16") to "empty-text inset in px; layout only, no effect on results",
        ("toolwindow/explorer/ExplorerPanel.kt" to "20") to "minimum wrap width in chars for the setup text; layout only, no effect on results",
        ("toolwindow/explorer/ExplorerPanel.kt" to "0.6f") to "initial splitter proportion; layout only, no effect on results",
        ("toolwindow/explorer/ExplorerPanel.kt" to "0.5f") to "initial split between related tests and survivors; layout only, no effect on results",
        ("toolwindow/explorer/ExplorerPanel.kt" to "0.17f") to "PassedBadge tick geometry as a fraction of the icon size; drawing only, no effect on results",
        ("toolwindow/explorer/ExplorerPanel.kt" to "0.25") to "PassedBadge tick geometry as a fraction of the icon size; drawing only, no effect on results",
        ("toolwindow/explorer/ExplorerPanel.kt" to "0.53") to "PassedBadge tick geometry as a fraction of the icon size; drawing only, no effect on results",
        ("toolwindow/explorer/ExplorerPanel.kt" to "0.43") to "PassedBadge tick geometry as a fraction of the icon size; drawing only, no effect on results",
        ("toolwindow/explorer/ExplorerPanel.kt" to "0.71") to "PassedBadge tick geometry as a fraction of the icon size; drawing only, no effect on results",
        ("toolwindow/explorer/ExplorerPanel.kt" to "0.76") to "PassedBadge tick geometry as a fraction of the icon size; drawing only, no effect on results",
        ("toolwindow/explorer/ExplorerPanel.kt" to "0.31") to "PassedBadge tick geometry as a fraction of the icon size; drawing only, no effect on results",
        ("toolwindow/explorer/ExplorerPreferencesConfigurable.kt" to "22") to "indent of the hint under the checkbox, in px; Swing layout, no effect on results",
        ("toolwindow/explorer/SetupProblemDetailsDialog.kt" to "640") to "setup-problem details dialog preferred width; Swing layout, no effect on results",
        ("toolwindow/explorer/SetupProblemDetailsDialog.kt" to "280") to "setup-problem details dialog preferred height; Swing layout, no effect on results",
        ("toolwindow/explorer/ExplorerPanel.kt" to "11") to "PassedBadge icon size in px; drawing only, no effect on results",
        ("toolwindow/explorer/AuditPane.kt" to "8") to "rows shown before the \"N more\" line; display only, no effect on results",
        ("toolwindow/explorer/IgnoreMarker.kt" to "120") to "longest reason accepted for an inline marker; keeps the written comment on one readable line, not configuration",
        ("config/ConfigSchema.kt" to "2") to "first configVersion that allows an inline ignoreMarker (ADR 0006); a format version, not configuration",
        ("config/ConfigVersionGuard.kt" to "2") to "newest configVersion this plugin writes (ADR 0006); a test pins it to the schema's enum maximum",
        ("toolwindow/explorer/IgnoreReasonDialog.kt" to "40") to "reason field width in columns; layout only, no effect on results",
        ("toolwindow/explorer/ExplorerPerTest.kt" to "\"The \$workspace adapter doesn't report which test killed a mutant\"") to "user-facing wording; the word test is not a path",
        ("config/ConfigLabels.kt" to "\"Unmutated test runs\"") to "display label of the baselineRuns setting; wording, not configuration",
        ("controller/FlakyNames.kt" to "\"\"\"flaky test: (.+)\$\"\"\"") to "reads the adapter's own `flaky test: <name>` warning line; protocol wording, not configuration",
        ("controller/MutantRerun.kt" to "\"no selected test reached it\"") to "a re-run verdict reason shown to the user; \"test\" is prose, not a path",
        ("controller/MutantRerun.kt" to "\"no test is recorded for it\"") to "a re-run verdict reason shown to the user; \"test\" is prose, not a path",
        ("toolwindow/explorer/ExplorerBadges.kt" to "\"1 flaky test\"") to "singular wording of the flaky-test banner label; display text, not configuration",
        ("toolwindow/explorer/ExplorerBadges.kt" to "10") to "how many flaky test names the expanded banner lists before `...and N more`; UI list length, no effect on results",
        ("wizard/AdapterDescriptor.kt" to "\"pre-test-filter\"") to "the descriptor vocabulary token for a mutator-selection mode; schema value, not configuration",
        ("toolwindow/explorer/DiffBase.kt" to "10") to "how many recent base refs the prompt remembers; UI history length, no effect on results",
        ("toolwindow/explorer/ExplorerStatus.kt" to "\"Write a test, or add a related-test pattern\"") to "a tooltip action sentence; \"test\" is prose, not a path",
        ("toolwindow/explorer/ExplorerSelection.kt" to "\"The selection has no related tests; add a test that covers it, then Refresh\"") to "a disabled-Run reason; \"test\" is prose, not a path",
        ("toolwindow/explorer/ExplorerSelection.kt" to "\"Tick at least one related test to run\"") to "a disabled-Run reason; \"test\" is prose, not a path",
        ("wizard/AdapterDescriptor.kt" to "\"/schema/adapter-descriptor.schema.json\"") to "bundled descriptor schema resource",
        ("report/HtmlExport.kt" to "\"/vendor/mutation-testing-elements/mutation-test-elements.js\"") to "bundled classpath resource holding the report viewer script, not a workspace path",
        ("report/HtmlExport.kt" to "\"<mutation-test-report-app id=\\\"app\\\"></mutation-test-report-app>\\n\"") to "markup of the exported HTML page; closing tag text, not a path",
        ("toolwindow/explorer/ExplorerTestLines.kt" to "\"This tool doesn't report which test killed a mutant\"") to "an empty-state sentence for the per-test tab; \"test\" is prose, not a path",
        ("wizard/AdapterDescriptor.kt" to "\"\$RESOURCE_ROOT/index.json\"") to "bundled index of the descriptor resources",
        ("wizard/AdapterDescriptor.kt" to "\"\$RESOURCE_ROOT/\${id.asText()}.json\"") to "bundled descriptor resource by id",
        ("wizard/SetupSummary.kt" to "\"\${o.paired} of \${o.total} have a matching test\"") to "user-facing message, not a path",
        ("wizard/SetupSummary.kt" to "\"No source file has a matching test; check the test naming settings\"") to "user-facing message, not a path",
        ("wizard/ui/SetupResultDialog.kt" to "8") to "UI padding in px; layout only, no effect on results",
        ("wizard/ui/SetupResultDialog.kt" to "6") to "UI padding in px; layout only, no effect on results",
        ("wizard/ui/SetupResultDialog.kt" to "2") to "UI padding in px; layout only, no effect on results",
        ("wizard/ui/SetupResultDialog.kt" to "12") to "UI indent in px and details text rows; layout only, no effect on results",
        ("wizard/ui/SetupResultDialog.kt" to "560") to "result dialog preferred width; Swing layout, no effect on results",
        ("wizard/ui/SetupResultDialog.kt" to "320") to "result dialog preferred height; Swing layout, no effect on results",
        ("wizard/ui/WizardDialog.kt" to "760") to "wizard dialog preferred width; Swing layout, no effect on results",
        ("wizard/ui/WizardDialog.kt" to "480") to "wizard dialog preferred height; Swing layout, no effect on results",
        ("wizard/ui/WizardDialog.kt" to "0.3f") to "preview splitter proportion; Swing layout",
        ("wizard/ui/WizardDialog.kt" to "12") to "scan-failure details text rows; layout only, no effect on results",
        ("wizard/ui/WizardDialog.kt" to "520") to "scan-failure dialog preferred width; Swing layout, no effect on results",
        ("wizard/ui/WizardDialog.kt" to "240") to "scan-failure dialog preferred height; Swing layout, no effect on results",
        ("wizard/ui/WizardDialog.kt" to "140") to "prerequisite hint box preferred height; Swing layout, no effect on results",
        ("wizard/ui/WizardDialog.kt" to "7") to "skipped-folder notes shown before the list scrolls; Swing layout, no effect on results",
        ("wizard/ui/WizardDialog.kt" to "2") to "column index of the workspace table's root column; Swing table model",
        ("wizard/BundledAdapters.kt" to "\"\$ROOT/index.json\"") to "bundled index of the adapter bundles the build writes",
        ("wizard/BundledAdapters.kt" to "\"\$ROOT/\$adapter/bundle.json\"") to "bundled adapter manifest the build writes",
        ("wizard/BundledAdapters.kt" to "\"\$ROOT/\$adapter/files.zip\"") to "bundled adapter archive the build writes",
        ("config/ConfigLayers.kt" to "\"\"\"^([A-Za-z]:[\\\\/]|[\\\\/]|~[\\\\/])\"\"\"") to "what an absolute path looks like on Windows and POSIX; syntax, not configuration",
        ("wizard/ConfigGenerator.kt" to "\"\"\"=([A-Za-z]:[\\\\/]|[\\\\/]|~[\\\\/])\"\"\"") to "the same, also after `=` in an argv option; syntax, not configuration",
        ("config/ConfigLayers.kt" to "\"\"\"^/[A-Za-z?]+$\"\"\"") to "a shell switch such as cmd /c, not a path; syntax, not configuration",
        ("wizard/ConfigGenerator.kt" to "4") to "the jobs prefill divisor, a wizard suggestion the user edits",
        ("wizard/PrerequisiteCheck.kt" to "5") to "seconds the version probe waits for its output readers after exit; a leftover child can hold the pipe",
        ("wizard/PrerequisiteCheck.kt" to "4096") to "stream read buffer size; plumbing, no effect on results",
        ("wizard/PrerequisiteCheck.kt" to "15") to "version-command timeout; a prerequisite probe, not an adapter command",
        ("wizard/WizardVerification.kt" to "\"0/\$total source files in scope have a related test (naming only); check \$rule\"") to "user-facing message, not a path",
        ("wizard/WizardVerification.kt" to "\"\$paired/\$total source files in scope have a related test (naming only)\$list\"") to "user-facing message, not a path",
        ("wizard/DescriptorTemplate.kt" to "\"\"\"\\\$\\\$\\{|\\\$\\{([^}]*)}\"\"\"") to "the config's own \${name} variable syntax and its \$\${ escape; protocol syntax, not configuration",
        ("wizard/WizardVerification.kt" to "600") to "upper bound for the wizard's own setup/prepare step; a first dart pub get or Gradle download can take minutes",
        ("wizard/WizardVerification.kt" to "10") to "how many unpaired targets the report lists",
        ("wizard/WizardVerification.kt" to "20") to "how many stderr lines a failure message shows",
        ("wizard/PrerequisiteGuide.kt" to "20") to "how many stderr lines a failed Run message shows",
        ("toolwindow/explorer/DismissedStore.kt" to "500") to "cap on remembered 'Tests Changed' dismissals; bounds the stored state, no effect on results",
        ("wizard/ConfigGenerator.kt" to "\"Use a path relative to the workspace, for example tool/mutate.sh, or an environment variable such as \\\${env:DART_HOME}.\"") to "user-facing refusal message; the example path is prose, not configuration",
        ("wizard/RegenerateDiff.kt" to "\"\$head: compare \$dir with the plugin's bundled \${BundledAdapters.ROOT}/\$adapter/files.zip.\"") to "user-facing message naming the bundled archive, not a configurable path",
        ("wizard/WorkspaceDetection.kt" to "\"Choose the folders to mutation-test. Each checked row becomes one workspace in the generated config.\"") to "user-facing instruction; \"test\" is prose, not a path",
        ("config/ConfigLabels.kt" to "\"Glob patterns for the test files.\"") to "settings-page help text; \"test\" is prose, not a path",
        ("config/ConfigLabels.kt" to "\"Glob patterns for test files that are ignored.\"") to "settings-page help text; \"test\" is prose, not a path",
        ("config/ConfigLabels.kt" to "\"tests/naming/*/test\"") to "a config key pattern from the schema, not a file path",
        ("config/ConfigLabels.kt" to "\"Naming rule test\"") to "settings-page label; \"test\" is prose, not a path",
        ("config/ConfigLabels.kt" to "\"The test-side pattern of one naming rule.\"") to "settings-page help text; \"test\" is prose, not a path",
        ("config/ConfigLabels.kt" to "\"How a report status shows in the test tree. The score does not change.\"") to "settings-page help text; \"test\" is prose, not a path",
        ("toolwindow/explorer/DefaultPrompt.kt" to "\"\"\"\n        Based on the logs from mutation tests session propose an improvement to the logic or the tests for {target} in order to handle the surviving mutants.\n        Make a decision on whether the survivor is an actual bug or rather a gap in the tests. Explain your reasoning and suggestion you're making.\n        Do not change anything yet, present your findings and wait for a verdict.\n\n        Related tests:\n        {tests}\n\n        Last run: {lastRun}\n\n        Surviving mutants:\n        {survivors}\n    \"\"\"") to "the default Copy as Prompt text; a user-editable template whose placeholders are the feature, not a hard-coded value",
        ("toolwindow/explorer/ExplorerModel.kt" to "\"Scanning folders and test files — the first load can take a few seconds\"") to "loading hint shown in the tool window; prose, not a path",
        ("report/Score.kt" to "100.0") to "a score is a percentage; Stryker's definition, which the spec fixes",
        ("controller/Reuse.kt" to "5") to "the MAX_REUSE_HOPS (ADR 0003) and ReuseSummary.NAMED named const declarations; each value is declared once, by name",
        ("controller/ChangedLines.kt" to "\"\"\"^@@ -\\S+ \\+(\\d+)(?:,(\\d+))? @@\"\"\"") to "reads git's own hunk header; output syntax of git, not configuration",
        ("controller/ChangedLines.kt" to "4") to "length of the `+++ ` file-header prefix in git's diff output; output syntax of git",
        ("controller/ChangedLines.kt" to "2") to "capture group of the hunk-header regex holding the line count; syntax of git's output",
        ("controller/GitChangedLines.kt" to "120L") to "seconds a git child may run before it is killed; plumbing, no effect on results",
        ("controller/GitChangedLines.kt" to "127") to "exit code reported when git cannot be started; the shell convention, not configuration",
        ("controller/GitChangedLines.kt" to "124") to "exit code reported when git is killed on timeout; the timeout(1) convention, not configuration",
        ("controller/GitChangedLines.kt" to "130") to "exit code reported when git is killed by Stop; the SIGINT shell convention, not configuration",
        ("controller/GitChangedLines.kt" to "50L") to "milliseconds between checks of a running git for exit, Stop and timeout; plumbing, no effect on results",
        ("controller/GitChangedLines.kt" to "5L") to "seconds to wait for a killed git to exit, so it releases its working directory on Windows; plumbing, no effect on results",
        ("controller/ToolHistoryDir.kt" to "\"[^A-Za-z0-9._-]\"") to "characters a directory name cannot keep; file-system syntax, not configuration",
    )

    /**
     * Entries whose literal is too common to allow file-wide: the reported line must also contain this
     * code fragment, so the same number used elsewhere in the file is still reported.
     */
    private val anchors = mapOf(
        ("toolwindow/explorer/ExplorerPanel.kt" to "11") to "SIZE = 11",
        ("wizard/ui/WizardDialog.kt" to "2") to "2 -> r.root",
        ("controller/Reuse.kt" to "5") to " = 5",
        ("toolwindow/explorer/ExplorerBadges.kt" to "10") to "MAX_LISTED = 10",
        ("controller/ChangedLines.kt" to "4") to "substring(4)",
        ("controller/ChangedLines.kt" to "2") to "groupValues[2]",
        ("controller/GitChangedLines.kt" to "120L") to "TIMEOUT_SECONDS = 120L",
        ("controller/GitChangedLines.kt" to "127") to "NOT_FOUND = 127",
        ("controller/GitChangedLines.kt" to "124") to "TIMED_OUT = 124",
        ("controller/GitChangedLines.kt" to "130") to "CANCELLED = 130",
        ("controller/GitChangedLines.kt" to "50L") to "POLL_MILLIS = 50L",
        ("controller/GitChangedLines.kt" to "5L") to "KILL_WAIT_SECONDS = 5L",
    )

    private fun lineText(v: Violation): String = Files.readAllLines(owner(v.file).resolve(v.file))[v.line - 1]

    private fun allowed(v: Violation, line: String): Boolean {
        val key = v.file to v.literal
        if (key !in allowList) return false
        return anchors[key]?.let { it in line } ?: true
    }

    /** Files directly in the root package, such as MutationTerms.kt. */
    private fun rootFiles() = roots.flatMap { root -> Files.list(root).use { s -> s.filter { Files.isRegularFile(it) && it.toString().endsWith(".kt") }.toList() }.map { root to it } }

    private fun violations() = (scanTree() + rootFiles().flatMap { (root, file) -> HardCodedScan.scan(root.relativize(file).toString(), Files.readString(file)) }).filter { !allowed(it, lineText(it)) }

    /** The trust refusal sentences live only in the execution policy; every surface asks it. */
    @Test
    fun `no trust refusal sentence is written outside the execution policy`() {
        val offenders = roots.flatMap { root ->
            Files.walk(root).use { stream ->
                stream.filter { it.toString().endsWith(".kt") }.toList().filter { file ->
                    val rel = root.relativize(file).toString().replace('\\', '/')
                    rel != "run/ExecutionPolicy.kt" && Files.readString(file).contains("you trust this project")
                }.map { root.relativize(it).toString() }
            }
        }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun `controller sources hold no hard-coded values outside the allow-list`() {
        assertEquals(emptyList<Violation>(), violations())
    }

    @Test
    fun `every allow-list entry is still used`() {
        val found = scanTree().map { it.file to it.literal }.toSet()
        assertEquals(emptySet<Pair<String, String>>(), allowList.keys - found)
    }

    @Test
    fun `every anchor names an allow-list entry and matches a reported line`() {
        assertEquals(emptySet<Pair<String, String>>(), anchors.keys - allowList.keys)
        val found = scanTree().filter { (it.file to it.literal) in anchors }
        anchors.forEach { (key, fragment) ->
            assertTrue(found.any { (it.file to it.literal) == key && fragment in lineText(it) }, "$key not found on a line with $fragment")
        }
    }

    @Test
    fun `an anchored literal on another line of the same file is not allowed`() {
        val stray = Violation("toolwindow/explorer/ExplorerBadges.kt", 1, Kind.NUMBER, "10")
        assertTrue(!allowed(stray, "val retries = 10"))
        assertTrue(allowed(stray, "const val MAX_LISTED = 10"))
    }

    private fun kinds(source: String) = HardCodedScan.scan("Planted.kt", source).map { it.kind }.toSet()

    @Test
    fun `a planted path is caught`() {
        assertTrue(Kind.PATH in kinds("val a = \"tool/mutation/run.sh\""))
        assertTrue(Kind.PATH in kinds("val a = \"mutation-reports\\\\runs.json\""))
        assertTrue(Kind.PATH in kinds("val a = \"lib\""))
        assertTrue(Kind.PATH in kinds("val a = \"_test\""))
        assertTrue(Kind.PATH in kinds("val a = \"x.dart\""))
    }

    @Test
    fun `a planted command name is caught`() {
        listOf("dart", "flutter", "bash", "gradle", "run.sh").forEach { assertTrue(Kind.COMMAND in kinds("val a = listOf(\"$it\")"), it) }
    }

    @Test
    fun `a planted regex is caught`() {
        assertTrue(Kind.REGEX in kinds("val a = Regex(\"x+y\")"))
        assertTrue(Kind.REGEX in kinds("val a = \"x+y\".toRegex()"))
        assertTrue(Kind.REGEX in kinds("val a = \"^\\\\s*mutant\""))
    }

    @Test
    fun `a planted prompt template is caught`() {
        assertTrue(Kind.TEMPLATE in kinds("val a = \"Kill the survivors in {target}\""))
    }

    @Test
    fun `a planted number is caught, but 0, 1 and comments are not`() {
        assertTrue(Kind.NUMBER in kinds("val timeout = 120"))
        assertTrue(Kind.NUMBER in kinds("val sample = 30L"))
        assertEquals(emptySet<Kind>(), kinds("val a = 0\nval b = 1 // sample 30, see lib/a.dart\n/* flutter 120 */"))
    }

    /** spec.md, "Hard-coded today": each row's literals, none of which may appear in the controller sources. */
    private val hardCodedToday = mapOf(
        "Paths" to listOf("mobile/app", "run.sh", "mutation-reports", "HISTORY.md", "Git\\bin", "dart-mutation-testing", "mutation-tmp"),
        "Layout" to listOf("pubspec.yaml", "_test.dart", "\"lib\"", "\"test\"", "\".dart\""),
        "Excludes" to listOf(".g.dart", ".freezed.dart", ".mocks.dart", "generated/"),
        "Numbers" to listOf("timeout = 120", "\"-j\""),
        "Commands" to listOf("tree.dart", "--file-reporter", "buildPlugin", "PATH="),
        "Env vars" to listOf("DART_MUTANT_TESTS", "DART_MUTANT_PROGRESS"),
        "Parsing" to listOf("\\u001B", "\\u250C"),
        "Results" to listOf("killed+timeout"),
        "Heuristics" to listOf("testWidgets"),
        "Text" to listOf("lib/ behaviour", "relative to mobile/app"),
    )

    @Test
    fun `no row of Hard-coded today is left in the controller sources`() {
        val texts = scanned.flatMap { pkg ->
            roots.map { it.resolve(pkg) }.filter(Files::isDirectory).flatMap { dir -> Files.walk(dir).use { it.filter(Files::isRegularFile).toList() } }.map { it to Files.readString(it) }
        }
        val left = hardCodedToday.flatMap { (row, probes) ->
            probes.flatMap { probe -> texts.filter { probe in it.second }.map { "$row: $probe in ${it.first}" } }
        }
        assertEquals(emptyList<String>(), left)
    }

    /** Names of the superseded Swing UI and Update Plugin, which no source may mention again. */
    private val removed = listOf("Commands", "testLineFor", "run.sh", "PluginZip")

    @Test
    fun `no source names the removed Swing UI or Update Plugin`() {
        val left = allFiles().flatMap { file ->
            val text = Files.readString(file)
            removed.filter { Regex("(?<!Mutation )\\b" + Regex.escape(it) + "\\b").containsMatchIn(text) }.map { "$it in $file" }
        }
        assertEquals(emptyList<String>(), left)
    }

    @Test
    fun `every package is scanned`() {
        val packages = roots.flatMap { root -> Files.walk(root).use { it.filter(Files::isRegularFile).toList() }.map { root.relativize(it.parent).joinToString("/") } }.filter { it.isNotEmpty() }.toSet()
        assertEquals(emptySet<String>(), packages.filter { p -> scanned.none { p == it || p.startsWith("$it/") } }.toSet())
    }
}
