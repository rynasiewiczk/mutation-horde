package pl.rynasiewicz.mutationtesting.cli

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ExportHtmlTest {
    @TempDir
    lateinit var root: Path

    private val out = ByteArrayOutputStream()
    private val err = ByteArrayOutputStream()

    private val report =
        """{"schemaVersion":"2","thresholds":{"high":80,"low":60},"files":{"lib/a.dart":{"language":"dart","source":"int a() => 1 + 2; // </script>\n","mutants":[{"id":"1","mutatorName":"ArithmeticOperator","replacement":"-","status":"Killed","location":{"start":{"line":1,"column":1},"end":{"line":1,"column":4}}}]}}}"""

    private fun store(runId: String = "r1") {
        root.resolve(".mutation-controller.json").writeText(
            """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"app","root":".",
                "sources":{"include":["lib/**/*.dart"]},"tests":{"include":["test/**/*_test.dart"],"preset":"dart"},
                "adapter":{"run":["run"],"events":"stdout"},
                "storage":{"reports":"runs","reportName":"{runId}.json"}}]}""",
        )
        val runs = Files.createDirectories(root.resolve("runs"))
        runs.resolve("$runId.json").writeText(report)
        runs.resolve("$runId.json.entry.json").writeText("""{"runId":"$runId","workspace":"app","finishedAtMillis":1,"report":"$runId.json","stableIds":true,"target":"lib"}""")
    }

    private fun export(vararg args: String) = ExportHtml(root, PrintStream(out), PrintStream(err)).run(args.toList())

    @Test
    fun `a stored run is written as one html file`() {
        store()
        val target = root.resolve("ci/report.html")
        assertEquals(0, export("r1", "--workspace", "app", "--out", target.toString()), err.toString())
        val html = target.readText()
        assertTrue(html.contains("mutation-test-report-app"))
        assertFalse(html.contains("int a() => 1 + 2; // </script>"))
        assertTrue(out.toString().contains("report.html"))
    }

    @Test
    fun `a missing run exits 64`() {
        store()
        assertEquals(64, export("nope", "--workspace", "app", "--out", root.resolve("x.html").toString()))
        assertTrue(err.toString().contains("no stored run 'nope'"))
        assertFalse(Files.exists(root.resolve("x.html")))
    }

    @Test
    fun `an unknown workspace and bad arguments exit 64`() {
        store()
        assertEquals(64, export("r1", "--workspace", "other"))
        assertEquals(64, export("--workspace", "app"))
        assertEquals(64, export("r1"))
        assertEquals(64, export("r1", "--workspace", "app", "--bogus"))
    }

    @Test
    fun `a missing config exits 64`() {
        assertEquals(64, export("r1", "--workspace", "app"))
    }
}
