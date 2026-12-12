package pl.rynasiewicz.mutationtesting.integration

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** The JS + TS fixture, no IDE: exact pins, a lockfile `npm ci` accepts, passing own tests, a consistent expectation file. */
class JsTsFixtureTest {
    private val fixtures: Path = Path.of(requireNotNull(System.getProperty("integration.fixtures.dir")) { "integration.fixtures.dir not set" })
    private val mapper = ObjectMapper()

    @Test
    fun `dependencies are pinned exactly and the lockfile root agrees`() {
        val pkg = mapper.readTree(fixtures.resolve("js-ts/package.json").toFile())
        val lock = mapper.readTree(fixtures.resolve("js-ts/package-lock.json").toFile())["packages"][""]["devDependencies"]
        assertEquals(setOf("@stryker-mutator/core", "@stryker-mutator/typescript-checker", "@stryker-mutator/vitest-runner", "typescript", "vitest"), pkg["devDependencies"].fieldNames().asSequence().toSet())
        for ((name, version) in pkg["devDependencies"].fields()) {
            assertTrue(Regex("""\d+\.\d+\.\d+""").matches(version.asText()), "$name is not pinned exactly: $version")
            assertEquals(version.asText(), lock[name].asText(), "lockfile root differs for $name")
        }
        assertEquals("10.1.1", pkg["devDependencies"]["@stryker-mutator/core"].asText())
    }

    @Test
    fun `the expectation file is consistent and path-ignored files are absent`() {
        val expected = mapper.readTree(fixtures.resolve("js-ts.expected.json").toFile())
        val statuses = expected["statuses"].properties().associate { it.key to it.value.asInt() }
        assertEquals(setOf("Killed", "Survived", "NoCoverage", "Timeout", "CompileError", "RuntimeError", "Ignored"), statuses.keys)
        val perFile = mutableMapOf<String, Int>()
        for ((_, counts) in expected["files"].properties()) for ((status, n) in counts.properties()) perFile.merge(status, n.asInt(), Int::plus)
        assertEquals(statuses.filterValues { it > 0 }, perFile, "per-file counts add up to the status totals")
        assertEquals(expected["killedPlusTimeout"].asInt(), statuses.getValue("Killed") + statuses.getValue("Timeout"))
        assertEquals(statuses.getValue("Timeout"), expected["timeouts"].size())
        assertEquals(statuses.getValue("Ignored"), expected["ignored"].size())
        assertFalse(expected["files"].has("src/ignored.js"))
        assertTrue(expected["absentFiles"].any { it.asText() == "src/ignored.js" })
        assertTrue(Files.isRegularFile(fixtures.resolve("js-ts/src/ignored.js")))
    }

    @Test
    fun `npm ci installs and the fixture's own tests pass on a copy`() {
        val copy = FixtureCopy.of("js-ts", fixtures)
        try {
            FixtureCopy.npmCi(copy)
            val (code, output) = FixtureCopy.npmTest(copy)
            assertEquals(0, code, output)
            assertEquals("", FixtureCopy.gitStatus(copy), "install and test must leave the copy clean")
        } finally {
            FixtureCopy.delete(copy)
        }
    }
}
