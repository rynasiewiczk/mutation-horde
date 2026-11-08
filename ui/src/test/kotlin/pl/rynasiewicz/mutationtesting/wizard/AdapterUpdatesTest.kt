package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.controller.AdapterStamp
import pl.rynasiewicz.mutationtesting.controller.AdapterTreeHash
import java.nio.file.Files
import java.nio.file.Path

class AdapterUpdatesTest {
    @TempDir
    lateinit var project: Path

    private val dart = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }

    private fun stamp(version: String, root: Path = project) {
        val file = AdapterStamp.path(root, dart.adapter)
        Files.createDirectories(file.parent)
        Files.writeString(file.parent.resolve("README.md"), "old\n")
        val hash = AdapterTreeHash.of(file.parent, dart.buildOutput)
        Files.writeString(file, ConfigJson.mapper.writeValueAsString(mapOf("version" to version, "hash" to hash)))
    }

    private fun updates(vararg roots: Path) = AdapterUpdates.find(roots.toList(), listOf(dart)) { "bundled" }

    @Test
    fun `a stamp with a different version is an update`() {
        stamp("older")
        assertEquals(listOf(AdapterUpdates.Update(project, "dart_mutant")), updates(project))
        assertEquals("Adapter update available: dart_mutant", AdapterUpdates.notice(updates(project)))
    }

    @Test
    fun `an edited stamped copy with a different version needs a manual merge`() {
        stamp("older")
        Files.writeString(AdapterStamp.path(project, dart.adapter).parent.resolve("README.md"), "edited\n")
        assertEquals(listOf(AdapterUpdates.Update(project, "dart_mutant", manualMerge = true)), updates(project))
        assertEquals("Adapter update available: dart_mutant (manual merge needed)", AdapterUpdates.notice(updates(project)))
    }

    @Test
    fun `one edited workspace among several flags the adapter for a manual merge`() {
        val clean = AdapterUpdates.Update(project, "dart_mutant")
        val edited = AdapterUpdates.Update(project.resolve("other"), "dart_mutant", manualMerge = true)
        assertEquals("Adapter update available: dart_mutant (manual merge needed)", AdapterUpdates.notice(listOf(clean, edited)))
        assertEquals("Adapter update available: dart_mutant", AdapterUpdates.notice(listOf(clean, clean.copy(workspaceRoot = project.resolve("b")))))
    }

    @Test
    fun `an edited stamped copy at the bundled version is not an update`() {
        stamp("bundled")
        Files.writeString(AdapterStamp.path(project, dart.adapter).parent.resolve("README.md"), "edited\n")
        assertEquals(emptyList<AdapterUpdates.Update>(), updates(project))
    }

    @Test
    fun `a malformed stamp is reported as a manual merge`() {
        val file = AdapterStamp.path(project, dart.adapter)
        Files.createDirectories(file.parent)
        Files.writeString(file, "not json")
        assertEquals(listOf(AdapterUpdates.Update(project, "dart_mutant", manualMerge = true)), updates(project))
    }

    @Test
    fun `a failing check is a notice, not swallowed`() {
        stamp("older")
        val notice = AdapterUpdates.check(listOf(project), listOf(dart)) { throw java.io.IOException("disk gone") }
        assertEquals("Adapter update check failed: disk gone", notice)
    }

    @Test
    fun `an equal stamp is not an update`() {
        stamp("bundled")
        assertEquals(emptyList<AdapterUpdates.Update>(), updates(project))
        assertNull(AdapterUpdates.notice(updates(project)))
    }

    @Test
    fun `a source-tree adapter without a stamp is not an update`() {
        Files.createDirectories(project.resolve("tool/mutation/adapters/dart_mutant"))
        assertEquals(emptyList<AdapterUpdates.Update>(), updates(project))
    }

    @Test
    fun `descriptors sharing one adapter report it once`() {
        stamp("older")
        val twin = dart.copy(id = "twin")
        assertEquals(1, AdapterUpdates.find(listOf(project, project), listOf(dart, twin)) { "bundled" }.size)
    }

    @Test
    fun `the regenerate path previews the bundled adapter over the stamped copy`() {
        Files.createDirectories(project.resolve("lib"))
        Files.writeString(project.resolve("pubspec.yaml"), "name: demo\n")
        stamp("older")

        val flow = WizardFlow(project, AdapterDescriptors.bundled(), mainRoot = project, cores = 4)
        flow.next()
        flow.next()
        flow.next()

        val preview = assertInstanceOf(RegenerateDiff.Result.Preview::class.java, flow.preview)
        assertTrue(preview.manualMerges.isEmpty(), preview.manualMerges.toString())
        val readme = preview.changes.single { it.path.endsWith(".mutation/adapters/dart_mutant/README.md") }
        assertEquals("old\n", readme.before)
    }
}
