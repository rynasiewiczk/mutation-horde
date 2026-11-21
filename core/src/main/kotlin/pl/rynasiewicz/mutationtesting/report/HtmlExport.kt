package pl.rynasiewicz.mutationtesting.report

import com.fasterxml.jackson.databind.JsonNode
import pl.rynasiewicz.mutationtesting.config.ConfigJson

/**
 * One self-contained HTML page showing a stored report with the vendored mutation-testing-elements bundle: the
 * bundle and the report JSON are inlined, so the page needs no network (see the NOTICE beside the bundle for the
 * pinned version and checksum).
 */
object HtmlExport {
    private const val BUNDLE = "/vendor/mutation-testing-elements/mutation-test-elements.js"

    private val bundle: String by lazy {
        val text = (HtmlExport::class.java.getResourceAsStream(BUNDLE) ?: error("missing resource $BUNDLE")).use { String(it.readBytes(), Charsets.UTF_8) }
        checkEmbeddable(text)
        text
    }

    /** Throws when [script] cannot sit inside an inline script element: a terminator, or the `<!--` + `<script` pair that makes the parser ignore the terminator. */
    internal fun checkEmbeddable(script: String) {
        check(!script.contains("</script", ignoreCase = true)) { "the vendored bundle contains a script terminator" }
        check(!(script.contains("<!--") && script.contains("<script", ignoreCase = true))) { "the vendored bundle opens a nested script inside a comment" }
    }

    fun render(report: MutationReport, title: String = "Mutation report"): String = render(report.toJson(), title)

    fun render(report: JsonNode, title: String = "Mutation report"): String {
        val json = escapeForScript(ConfigJson.mapper.writeValueAsString(report))
        return buildString {
            append("<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
            append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n")
            append("<title>").append(escapeHtml(title)).append("</title>\n</head>\n<body>\n")
            append("<mutation-test-report-app id=\"app\"></mutation-test-report-app>\n")
            append("<script type=\"application/json\" id=\"report-data\">").append(json).append("</script>\n")
            append("<script>\n").append(bundle).append("\n</script>\n")
            append("<script>\ndocument.getElementById('app').report = JSON.parse(document.getElementById('report-data').textContent);\n</script>\n")
            append("</body>\n</html>\n")
        }
    }

    /** `<` becomes a JSON escape, so source text such as `</script>` or `<!--` cannot end or open anything in the page; the JSON value is unchanged. */
    internal fun escapeForScript(json: String): String = json.replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

    private fun escapeHtml(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
