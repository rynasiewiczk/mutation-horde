package pl.rynasiewicz.mutationtesting.config

import com.fasterxml.jackson.annotation.JsonProperty
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import pl.rynasiewicz.mutationtesting.config.LocalOverridesWriter.Field
import pl.rynasiewicz.mutationtesting.config.RunDefaultsForm.Edit

class RunDefaultsFormTest {
    private fun q(text: String) = text.replace('\'', '"')

    private fun committed(capabilities: String = "'mutantTimeout', 'parallelJobs', 'sample'", defaults: String = "'timeout': 160") =
        q("{'configVersion': 1, 'protocolVersion': 1, 'workspaces': [{'name': 'app', 'root': 'app', 'adapter': {'run': ['bash', 'run.sh'], 'capabilities': [$capabilities]}, 'defaults': {$defaults}}]}")

    private fun form(committed: String, local: String? = null, name: String? = "app"): RunDefaultsForm {
        val root = Files.createTempDirectory("run-defaults-form")
        Files.writeString(root.resolve(ConfigFiles.COMMITTED), committed)
        local?.let { Files.writeString(root.resolve(ConfigFiles.LOCAL), it) }
        val rows = ConfigOverview.of(ConfigLoader.load(root, emptyList())) as ConfigOverview.Values
        val section = OverviewModel.of(rows.rows, null).workspaces.single().copy(name = name)
        return RunDefaultsForm(committed, local, section)
    }

    private fun RunDefaultsForm.field(field: Field) = fields.single { it.field == field }

    @Test
    fun `every capability has a wire name taken from its JsonProperty`() {
        Capability.entries.forEach {
            val annotation = Capability::class.java.getField(it.name).getAnnotation(JsonProperty::class.java)
            assertNotNull(annotation, it.name)
            assertEquals(annotation.value, it.wireName)
        }
        assertEquals("mutantTimeout", Capability.MUTANT_TIMEOUT.wireName)
    }

    @Test
    fun `a field shows with its capability and hides without one`() {
        assertEquals(listOf(Field.TIMEOUT, Field.JOBS, Field.SAMPLE), form(committed()).fields.map { it.field })
        assertEquals(listOf(Field.TIMEOUT), form(committed("'mutantTimeout'")).fields.map { it.field })
    }

    @Test
    fun `an existing override shows a field the adapter does not declare`() {
        val local = q("{'workspaces': [{'name': 'app', 'defaults': {'jobs': 2}}]}")
        val shown = form(committed("'mutantTimeout'"), local).fields
        assertEquals(listOf(Field.TIMEOUT, Field.JOBS), shown.map { it.field })
        assertTrue(shown.last().hasOverride)
    }

    @Test
    fun `original is the effective value and the project value is the committed one`() {
        val local = q("{'workspaces': [{'name': 'app', 'defaults': {'timeout': 300}}]}")
        val timeout = form(committed(), local).field(Field.TIMEOUT)
        assertEquals("300", timeout.original)
        assertEquals(160, timeout.projectValue)
        assertTrue(timeout.hasOverride)
        val jobs = form(committed(), local).field(Field.JOBS)
        assertEquals("", jobs.original)
        assertNull(jobs.projectValue)
        assertFalse(jobs.hasOverride)
    }

    @Test
    fun `an unnamed workspace has no fields and says it needs a name`() {
        val unnamed = form(committed(), name = null)
        assertTrue(unnamed.fields.isEmpty())
        assertTrue(unnamed.needsName)
        assertFalse(form(committed()).needsName)
    }

    @Test
    fun `modified is a changed text or a requested reset`() {
        val form = form(committed())
        assertFalse(form.modified(Edit(Field.TIMEOUT, " 160 ")))
        assertTrue(form.modified(Edit(Field.TIMEOUT, "161")))
        assertTrue(form.modified(Edit(Field.TIMEOUT, "160", reset = true)))
    }

    @Test
    fun `reset text is the project value or blank`() {
        val form = form(committed())
        assertEquals("160", form.resetText(Field.TIMEOUT))
        assertEquals("", form.resetText(Field.JOBS))
    }

    @Test
    fun `changes keeps a typed value, even after a reset, and blanks the rest`() {
        val local = q("{'workspaces': [{'name': 'app', 'defaults': {'sample': 5}}]}")
        val form = form(committed(), local)
        val changes = form.changes(listOf(Edit(Field.TIMEOUT, "300"), Edit(Field.SAMPLE, "45", reset = true), Edit(Field.JOBS, " ")))
        assertEquals(
            listOf(
                LocalOverridesWriter.Change("app", Field.TIMEOUT, "300"),
                LocalOverridesWriter.Change("app", Field.SAMPLE, "45"),
                LocalOverridesWriter.Change("app", Field.JOBS, null),
            ),
            changes,
        )
    }

    @Test
    fun `a value typed after a reset is written, not dropped`() {
        val local = q("{'workspaces': [{'name': 'app', 'defaults': {'timeout': 300}}]}")
        val written = form(committed(), local).apply(listOf(Edit(Field.TIMEOUT, "45", reset = true))) as LocalOverridesWriter.Result.Written
        assertEquals(45, ConfigJson.read(written.text).at("/workspaces/0/defaults/timeout").asInt())
    }

    @Test
    fun `modified compares with the given original when the page has applied an edit`() {
        val form = form(committed())
        assertFalse(form.modified(Edit(Field.TIMEOUT, "300"), original = "300"))
        assertTrue(form.modified(Edit(Field.TIMEOUT, "160"), original = "300"))
    }

    @Test
    fun `apply writes the edit and reports an invalid value`() {
        val form = form(committed())
        val written = form.apply(listOf(Edit(Field.TIMEOUT, "300"))) as LocalOverridesWriter.Result.Written
        assertEquals(300, ConfigJson.read(written.text).at("/workspaces/0/defaults/timeout").asInt())
        assertTrue(form.apply(listOf(Edit(Field.TIMEOUT, "0"))) is LocalOverridesWriter.Result.Invalid)
        assertEquals(LocalOverridesWriter.Result.Unchanged, form.apply(listOf(Edit(Field.TIMEOUT, "160"))))
    }

    @Test
    fun `reset to the project value leaves no key`() {
        val local = q("{'workspaces': [{'name': 'app', 'defaults': {'timeout': 300}}]}")
        val form = form(committed(), local)
        val written = form.apply(listOf(Edit(Field.TIMEOUT, form.resetText(Field.TIMEOUT), reset = true))) as LocalOverridesWriter.Result.Written
        assertTrue(ConfigJson.read(written.text).path("workspaces").isMissingNode)
    }
}
