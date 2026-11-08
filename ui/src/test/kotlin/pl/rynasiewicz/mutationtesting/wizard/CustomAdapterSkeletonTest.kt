package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.BuiltInDefaults
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigMerge
import pl.rynasiewicz.mutationtesting.config.ConfigSchema
import pl.rynasiewicz.mutationtesting.config.MutationConfig
import pl.rynasiewicz.mutationtesting.controller.AdapterProcess
import pl.rynasiewicz.mutationtesting.controller.CommandRunner
import pl.rynasiewicz.mutationtesting.controller.EditorLock
import pl.rynasiewicz.mutationtesting.controller.FakeNode
import pl.rynasiewicz.mutationtesting.controller.ProcNode
import pl.rynasiewicz.mutationtesting.controller.ProcessLauncher
import pl.rynasiewicz.mutationtesting.controller.RecordingObserver
import pl.rynasiewicz.mutationtesting.controller.RunContext
import pl.rynasiewicz.mutationtesting.controller.RunSlots
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.readText
import kotlin.io.path.writeText

class CustomAdapterSkeletonTest {
    @TempDir
    lateinit var root: Path

    private fun config(workspace: ObjectNode): ObjectNode = ConfigJson.mapper.createObjectNode()
        .put("configVersion", 1).put("protocolVersion", 1)
        .also { it.putArray("workspaces").add(workspace) }

    @Test
    fun `empty describe and run fail schema validation at those paths`() {
        val errors = ConfigSchema.validate(config(CustomAdapterSkeleton.create("custom", ".").workspace))

        val pointers = errors.map { it.pointer }.toSet()
        assertTrue("/workspaces/0/adapter/describe" in pointers, errors.toString())
        assertTrue("/workspaces/0/adapter/run" in pointers, errors.toString())
    }

    @Test
    fun `the skeleton mutates in place`() {
        val workspace = CustomAdapterSkeleton.create("custom", ".").workspace

        assertTrue(workspace["adapter"]["mutatesInPlace"].asBoolean())
    }

    @Test
    fun `the skeleton links the adapter authoring guide`() {
        val skeleton = CustomAdapterSkeleton.create("custom", ".")

        assertEquals(CustomAdapterSkeleton.AUTHORING_GUIDE, skeleton.guide)
        assertTrue(skeleton.guide.startsWith("https://") && skeleton.guide.endsWith("adapter-authoring.md"), skeleton.guide)
    }

    @Test
    fun `a run with the skeleton config filled in takes the snapshot-and-restore path`() {
        val workspace = CustomAdapterSkeleton.create("custom", ".").workspace
        (workspace["adapter"] as ObjectNode).also {
            it.putArray("describe").add("describe")
            it.putArray("run").add("run").add("\${target}")
        }
        val merged = ConfigMerge.merge(BuiltInDefaults.tree, listOf(config(workspace)))
        assertEquals(emptyList<Any>(), ConfigSchema.validate(merged))
        val configured = MutationConfig.fromJson(merged).workspaces!!.single()
        val target = root.resolve("src/a.c").also { Files.createDirectories(it.parent); it.writeText("original") }
        val journal = root.resolve(".journal/run.json")
        var journalledBeforeRun = false
        val launcher = ProcessLauncher { argv, _, _ ->
            journalledBeforeRun = Files.exists(journal)
            target.writeText("mutated by ${argv.first()}")
            exited(1)
        }
        val context = RunContext(root, mapOf("target" to "src/a.c"), { null }, targetFiles = listOf(target), journal = journal)

        CommandRunner(launcher, RunSlots(), NoEditorLock).run(configured, context, RecordingObserver())

        assertTrue(journalledBeforeRun)
        assertEquals("original", target.readText())
        assertFalse(Files.exists(journal))
    }

    @Test
    fun `a run with the unfilled skeleton is a config problem and launches nothing`() {
        val merged = ConfigMerge.merge(BuiltInDefaults.tree, listOf(config(CustomAdapterSkeleton.create("custom", ".").workspace)))
        val configured = MutationConfig.fromJson(merged).workspaces!!.single()
        var launched = false
        val launcher = ProcessLauncher { _, _, _ -> launched = true; exited(0) }

        val result = CommandRunner(launcher, RunSlots(), NoEditorLock).run(configured, RunContext(root, emptyMap(), { null }), RecordingObserver())

        assertFalse(launched)
        val problem = result.outcome as pl.rynasiewicz.mutationtesting.controller.RunOutcome.ConfigProblem
        assertTrue("adapter.run is empty" in problem.message, problem.message)
    }

    @Test
    fun `an empty name is rejected with a reason`() {
        val reasons = CustomAdapterSkeleton.validate(" ", ".", emptyList(), root)

        assertEquals(listOf(CustomAdapterSkeleton.NAME_EMPTY), reasons)
    }

    @Test
    fun `a duplicate name is rejected with a reason naming it`() {
        val reasons = CustomAdapterSkeleton.validate("app", ".", listOf("app"), root)

        assertEquals(1, reasons.size, reasons.toString())
        assertTrue("\"app\"" in reasons.single(), reasons.single())
    }

    @Test
    fun `a root outside the project is rejected with a reason`() {
        val reasons = CustomAdapterSkeleton.validate("x", "../elsewhere", emptyList(), root)

        assertEquals(listOf(CustomAdapterSkeleton.ROOT_OUTSIDE), reasons)
    }

    @Test
    fun `an absolute root is rejected as outside the project`() {
        val outside = root.parent.resolve("other").toString()

        assertEquals(listOf(CustomAdapterSkeleton.ROOT_OUTSIDE), CustomAdapterSkeleton.validate("x", outside, emptyList(), root))
    }

    @Test
    fun `all problems are reported together`() {
        val reasons = CustomAdapterSkeleton.validate("", "../x", emptyList(), root)

        assertEquals(listOf(CustomAdapterSkeleton.NAME_EMPTY, CustomAdapterSkeleton.ROOT_OUTSIDE), reasons)
    }

    @Test
    fun `a valid name and root inside the project pass`() {
        assertEquals(emptyList<String>(), CustomAdapterSkeleton.validate("tool", "sub/dir", listOf("app"), root))
        assertEquals(emptyList<String>(), CustomAdapterSkeleton.validate("tool", ".", listOf("app"), root))
    }

    @Test
    fun `the keys to fill are the adapter keys the skeleton leaves failing validation`() {
        assertEquals(listOf("describe", "run"), CustomAdapterSkeleton.keysToFill())
    }

    @Test
    fun `the finish notice lists exactly the keys to fill`() {
        val notice = CustomAdapterSkeleton.finishNotice("tool", listOf("alpha", "beta"))

        assertTrue("adapter.alpha" in notice && "adapter.beta" in notice, notice)
        assertTrue("\"tool\"" in notice, notice)
        assertFalse("adapter.describe" in notice, notice)
        assertFalse("\${" in notice, notice)
    }

    private fun exited(code: Int) = object : AdapterProcess {
        override val stdout: InputStream = ByteArrayInputStream(ByteArray(0))
        override val stderr: InputStream = ByteArrayInputStream(ByteArray(0))
        override val tree: ProcNode = FakeNode("run")
        override fun waitFor(timeout: Duration) = true
        override fun exitCode() = code
    }

    private object NoEditorLock : EditorLock {
        override fun lock(files: List<Path>) = Unit
        override fun unlock(files: List<Path>) = Unit
    }
}
