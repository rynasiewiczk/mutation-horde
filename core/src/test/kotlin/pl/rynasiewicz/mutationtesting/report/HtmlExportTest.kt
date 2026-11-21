package pl.rynasiewicz.mutationtesting.report

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import java.io.File

class HtmlExportTest {
    private fun text(name: String) = javaClass.getResource("/reports/$name")!!.readText()
    private val report get() = MutationReport.read(text("every-status.json"))

    private fun embedded(html: String): String {
        val open = "<script type=\"application/json\" id=\"report-data\">"
        val start = html.indexOf(open) + open.length
        return html.substring(start, html.indexOf("</script>", start))
    }

    @Test
    fun `output references no remote script or stylesheet`() {
        val html = HtmlExport.render(report)
        assertFalse(Regex("""<script[^>]*\ssrc\s*=""", RegexOption.IGNORE_CASE).containsMatchIn(html))
        assertFalse(Regex("""<link[^>]*\shref\s*=""", RegexOption.IGNORE_CASE).containsMatchIn(html))
        // The bundle's own JS holds a documentation URL that it renders as an anchor; only the page markup is checked here.
        val markup = html.replace(Regex("""<script[^>]*>.*?</script>""", RegexOption.DOT_MATCHES_ALL), "")
        assertFalse(Regex("""(src|href)\s*=\s*["']?https?://""", RegexOption.IGNORE_CASE).containsMatchIn(markup))
        assertTrue(html.contains("mutation-test-report-app"))
    }

    @Test
    fun `the report JSON round-trips through the page`() {
        val original = report.toJson()
        assertEquals(original, ConfigJson.read(embedded(HtmlExport.render(original))))
    }

    @Test
    fun `a script terminator in source text is escaped`() {
        val tree = report.toJson().deepCopy<ObjectNode>()
        val file = tree["files"].fields().next().value as ObjectNode
        file.put("source", "var s = '</script><script>alert(1)</script><!--';")
        val html = HtmlExport.render(tree)
        assertFalse(embedded(html).contains("</script", ignoreCase = true))
        assertFalse(embedded(html).contains("<!--"))
        assertEquals(tree, ConfigJson.read(embedded(html)))
    }

    @Test
    fun `the title is html-escaped`() {
        assertTrue(HtmlExport.render(report, "a <b> & c").contains("<title>a &lt;b&gt; &amp; c</title>"))
    }

    @Test
    fun `the vendored folder ships the upstream licence and a notice naming the pinned version and checksum`() {
        val dir = File(javaClass.getResource("/vendor/mutation-testing-elements/LICENSE")!!.toURI()).parentFile
        assertTrue(File(dir, "LICENSE").readText().contains("Apache License"))
        val notice = File(dir, "NOTICE").readText()
        assertTrue(Regex("""Pinned version: \d+\.\d+\.\d+""").containsMatchIn(notice))
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(File(dir, "mutation-test-elements.js").readBytes()).joinToString("") { "%02x".format(it) }
        assertTrue(notice.contains("sha256: $sha"), "NOTICE checksum matches the vendored bundle")
    }

    @Test
    fun `a script body that could end or confuse the inline script element is rejected`() {
        HtmlExport.checkEmbeddable("var a = '<!-- comment -->';")
        assertThrows(IllegalStateException::class.java) { HtmlExport.checkEmbeddable("x = '</SCRIPT>'") }
        assertThrows(IllegalStateException::class.java) { HtmlExport.checkEmbeddable("x = '<!--'; y = '<script>'") }
    }
}
