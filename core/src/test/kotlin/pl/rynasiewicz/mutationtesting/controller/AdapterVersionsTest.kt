package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AdapterVersionsTest {
    @Test
    fun `an equal or newer version is enough`() {
        assertNull(AdapterVersions.problem("1.1.0", "1.1.0"))
        assertNull(AdapterVersions.problem("1.1.0", "1.1.1"))
        assertNull(AdapterVersions.problem("1.1.0", "2.0"))
    }

    @Test
    fun `an older version fails and the message names both versions`() {
        val message = AdapterVersions.problem("1.1.0", "1.0.0")!!
        assertTrue("1.0.0" in message && "1.1.0" in message, message)
    }

    @Test
    fun `a version that was not reported fails and names the required one`() {
        listOf(null, "", "  ", AdapterDescription.UNTRACKED).forEach {
            val message = AdapterVersions.problem("1.1.0", it)!!
            assertTrue("1.1.0" in message && "no version" in message, message)
            assertTrue("update the adapter" !in message, message)
        }
    }

    @Test
    fun `versions compare numerically, segment by segment`() {
        assertTrue(AdapterVersions.compare("1.10.0", "1.9.0") > 0)
        assertTrue(AdapterVersions.compare("1.9.0", "1.10.0") < 0)
        assertEquals(0, AdapterVersions.compare("1.1", "1.1.0"))
        assertEquals(0, AdapterVersions.compare("1.1.0-SNAPSHOT", "1.1.0"))
        assertNull(AdapterVersions.problem("1.9.0", "1.10.0"))
    }
}
