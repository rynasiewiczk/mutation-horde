package pl.rynasiewicz.mutationtesting.console

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import pl.rynasiewicz.mutationtesting.report.ReportPaths
import java.nio.file.Files
import java.nio.file.Path

/** [MutantLocator.target] resolves a position from the file and document alone, so it needs no PSI (C# in Rider has none). */
class MutantLocatorTargetPlatformTest : BasePlatformTestCase() {
    private lateinit var dir: Path
    private lateinit var locator: MutantLocator

    override fun setUp() {
        super.setUp()
        dir = Files.createTempDirectory("locator-target")
        Files.createDirectories(dir.resolve("src"))
        Files.writeString(dir.resolve("src/Discount.cs"), "ab\ncdef\ngh\n")
        locator = MutantLocator(ReportPaths(dir, null))
    }

    override fun tearDown() {
        try {
            dir.toFile().deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    fun `test a position resolves to a document offset`() {
        val target = locator.target("src/Discount.cs:2:3")!!
        assertEquals("Discount.cs", target.file.name)
        assertEquals(5, target.offset) // line 2 starts at 3, column 3 is the third character
    }

    fun `test a path without a position has no offset`() {
        assertNull(locator.target("src/Discount.cs")!!.offset)
    }

    fun `test a missing file or a line past the end is null`() {
        assertNull(locator.target("src/Gone.cs:1:1"))
        assertNull(locator.target("src/Discount.cs:99:1"))
    }
}
