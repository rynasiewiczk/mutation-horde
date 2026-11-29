package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText

class UsedTestsTest {
    @TempDir
    lateinit var root: Path

    private val chosen = mapOf("test/a_test.dart" to listOf("naming:a"), "test/arch_test.dart" to listOf("always"))
    private val all = listOf("test/a_test.dart", "test/arch_test.dart", "test/b_test.dart")

    @Test
    fun `a restricted run uses only the chosen tests, with their provenance`() {
        assertEquals(chosen, UsedTests.select(restricted = true, chosen = chosen, allTests = all))
    }

    @Test
    fun `a run uses its selection only when the adapter selects tests, otherwise every test, and none known is null`() {
        assertEquals(chosen, UsedTests.ofRun(restricted = true, selectsTests = true, chosen = chosen, allTests = all))
        assertEquals(all.toSet(), UsedTests.ofRun(restricted = true, selectsTests = false, chosen = chosen, allTests = all)!!.keys)
        assertEquals(all.toSet(), UsedTests.ofRun(restricted = false, selectsTests = true, chosen = chosen, allTests = all)!!.keys)
        assertNull(UsedTests.ofRun(restricted = true, selectsTests = false, chosen = chosen, allTests = emptyList()))
        assertNull(UsedTests.ofRun(restricted = true, selectsTests = true, chosen = emptyMap(), allTests = all))
    }

    @Test
    fun `an unrestricted run uses every test`() {
        val used = UsedTests.select(restricted = false, chosen = chosen, allTests = all)
        assertEquals(all.toSet(), used!!.keys)
        assertEquals(listOf(UsedTests.ALL), used.getValue("test/b_test.dart"))
    }

    @Test
    fun `a restricted run with no provenance records the test set as unknown`() {
        assertNull(UsedTests.select(restricted = true, chosen = emptyMap(), allTests = all))
    }

    @Test
    fun `an unrestricted run whose discovery found no tests records the test set as unknown`() {
        assertNull(UsedTests.select(restricted = false, chosen = chosen, allTests = emptyList()))
    }

    @Test
    fun `an unknown test set hashes to unknown`() {
        assertNull(UsedTests.hash(root, null))
    }

    @Test
    fun `each used test is hashed, and a missing file is left out rather than hashed as empty`() {
        Files.createDirectories(root.resolve("test"))
        root.resolve("test/a_test.dart").writeText("a")
        val hashed = UsedTests.hash(root, chosen)
        assertEquals(mapOf("test/a_test.dart" to UsedTest(Watch.hash("a".toByteArray()), listOf("naming:a"))), hashed)
    }
}
