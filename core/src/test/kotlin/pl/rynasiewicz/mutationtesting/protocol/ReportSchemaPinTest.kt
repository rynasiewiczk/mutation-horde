package pl.rynasiewicz.mutationtesting.protocol

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/**
 * The bundled report schema is the pinned upstream file, unchanged (release spec 15, ADR 0005 "report schemaVersion
 * follows the pin"). The hash is of `src/mutation-testing-report-schema.json` in the npm package
 * mutation-testing-report-schema [PINNED]; moving the pin changes the file, this hash and the version named in the
 * protocol schema and the adapter-authoring guide in one commit.
 */
class ReportSchemaPinTest {
    private val resource = "/schema/mutation-testing-report-schema.json"

    private fun sha256(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.replace("\r\n", "\n").toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun `the bundled report schema equals the pinned upstream file`() {
        val bundled = javaClass.getResource(resource)!!.readText()
        assertEquals(UPSTREAM_SHA256, sha256(bundled), "the bundled report schema differs from mutation-testing-report-schema $PINNED")
        assertEquals("http://stryker-mutator.io/report.schema.json", ConfigJson.read(bundled)["\$id"].asText())
    }

    @Test
    fun `the protocol schema and the adapter-authoring guide name the same pin`() {
        val protocol = javaClass.getResource(ProtocolSchema.RESOURCE)!!.readText()
        assertTrue("mutation-testing-report-schema $PINNED" in protocol, "protocol schema does not name $PINNED")
        val guide = Files.readString(Path.of("../docs/adapter-authoring.md"))
        assertTrue(Regex("""mutation-testing-report-schema\]\([^)]*\) ${Regex.escape(PINNED)}""").containsMatchIn(guide), "adapter-authoring.md does not name $PINNED")
    }

    private companion object {
        const val PINNED = "3.9.0"
        const val UPSTREAM_SHA256 = "404575e9264686dbf85c399f6531fdb489bebc3146e7e1d793b8083bc6a041ae"
    }
}
