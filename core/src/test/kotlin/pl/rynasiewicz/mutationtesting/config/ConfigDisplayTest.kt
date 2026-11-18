package pl.rynasiewicz.mutationtesting.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConfigDisplayTest {
    private fun show(pointer: String, json: String, unit: String? = null) = ConfigDisplay.format(pointer, json, unit)

    @Test
    fun `an argv is a command with elements that need it quoted`() {
        assertEquals("""bash "my run.sh" --flag""", show("/workspaces/0/adapter/run", """["bash","my run.sh","--flag"]""").text)
        assertEquals("""echo "say \"hi\""""", show("/workspaces/0/adapter/prepare", """["echo","say \"hi\""]""").text)
        assertEquals("""run """"", show("/workspaces/0/adapter/windows/run", """["run",""]""").text)
    }

    @Test
    fun `an empty argv shows none`() {
        assertEquals("(none)", show("/workspaces/0/adapter/run", "[]").text)
    }

    @Test
    fun `a boolean shows Yes or No`() {
        assertEquals("Yes", show("/workspaces/0/defaults/nested", "true").text)
        assertEquals("No", show("/workspaces/0/defaults/nested", "false").text)
    }

    @Test
    fun `a camelCase capability shows as words`() {
        assertEquals("list imports, parallel jobs", show("/workspaces/0/adapter/capabilities", """["listImports","parallelJobs"]""").text)
    }

    @Test
    fun `a list of patterns is comma separated`() {
        assertEquals("lib/**, test/**", show("/workspaces/0/sources/include", """["lib/**","test/**"]""").text)
    }

    @Test
    fun `a number shows with its unit`() {
        assertEquals("120 seconds", show("/workspaces/0/defaults/timeout", "120", "seconds").text)
        assertEquals("4", show("/workspaces/0/defaults/jobs", "4").text)
        assertEquals("80%", show("/workspaces/0/results/thresholds/high", "80", "%").text)
    }

    @Test
    fun `a null shows not set`() {
        assertEquals("(not set)", show("/workspaces/0/defaults/sample", "null").text)
    }

    @Test
    fun `one line of 120 characters is shown whole and 121 is truncated`() {
        val exact = "a".repeat(120)
        val whole = show("/workspaces/0/prompts/x", "\"$exact\"")
        assertEquals(exact, whole.text)
        assertFalse(whole.hasMore)
        val longer = show("/workspaces/0/prompts/x", "\"${exact}b\"")
        assertEquals("$exact…", longer.text)
        assertTrue(longer.hasMore)
        assertEquals("${exact}b", longer.full)
    }

    @Test
    fun `a multi-line text is cut to its first line`() {
        val shown = show("/workspaces/0/prompts/x", "\"first\\nsecond\"")
        assertEquals("first…", shown.text)
        assertTrue(shown.hasMore)
        assertEquals("first\nsecond", shown.full)
    }

    @Test
    fun `an object leaf falls back to compact JSON`() {
        assertEquals("""{"a":1,"b":[2]}""", show("/workspaces/0/results/statusMap/Killed", """{"a":1,"b":[2]}""").text)
    }

    @Test
    fun `an OS override says which systems it applies to`() {
        assertEquals("Windows only", ConfigDisplay.osNote(Os.WINDOWS))
        assertEquals("macOS and Linux only", ConfigDisplay.osNote(Os.LINUX))
        assertNull(ConfigDisplay.osNote(null))
    }
}
