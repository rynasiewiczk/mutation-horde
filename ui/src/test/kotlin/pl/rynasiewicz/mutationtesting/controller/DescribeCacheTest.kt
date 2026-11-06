package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Adapter
import pl.rynasiewicz.mutationtesting.config.Workspace
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.writeText

class DescribeCacheTest {
    @TempDir
    lateinit var root: Path

    private val tool: Path by lazy { root.resolve("bin/tool").also { Files.createDirectories(it.parent); it.writeText("v1") } }

    private fun json(version: String = "0.5.1", mutators: String = """["b","a"]""") =
        """{"adapter":{"id":"dart_mutant","version":"1.0.0"},"tool":{"name":"dart_mutant","version":"$version"},"sdk":{"name":"dart","version":"3.9.0"},"mutators":$mutators,"inputs":["${tool.toString().replace("\\", "/")}"]}"""

    private fun workspace(describe: List<String>? = listOf("describe"), run: List<String> = listOf("run")) =
        Workspace(name = "app", adapter = Adapter(run = run, describe = describe))

    private inner class Counting(var output: () -> CaptureOutcome? = { CaptureOutcome.Printed(json()) }) {
        var calls = 0
        fun cache() = DescribeCache { ws -> calls++; if (ws.adapter!!.describe == null) null else output() }
    }

    @Test
    fun `a valid description becomes fingerprint keys, mutators sorted`() {
        val result = Counting().cache().get(workspace(), root)
        assertEquals(
            mapOf(
                "adapter.id" to "dart_mutant", "adapter.version" to "1.0.0", "tool.name" to "dart_mutant",
                "tool.version" to "0.5.1", "sdk.version" to "3.9.0", "mutators" to "a,b",
            ),
            result.keys,
        )
        assertNull(result.problem)
    }

    @Test
    fun `null mutators read as untracked`() {
        val result = Counting { CaptureOutcome.Printed(json(mutators = "null")) }.cache().get(workspace(), root)
        assertEquals(AdapterDescription.UNTRACKED, result.keys["mutators"])
    }

    @Test
    fun `schema-invalid output is rejected with a problem and every key untracked`() {
        val result = Counting { CaptureOutcome.Printed("""{"tool":{"name":"t","version":"1"}}""") }.cache().get(workspace(), root)
        assertEquals(AdapterDescription.untrackedKeys(), result.keys)
        assertTrue(result.problem!!.contains("describe"))
    }

    @Test
    fun `output that is not JSON is rejected with a problem`() {
        val result = Counting { CaptureOutcome.Printed("dart_mutant 0.5.1") }.cache().get(workspace(), root)
        assertEquals(AdapterDescription.untrackedKeys(), result.keys)
        assertTrue(result.problem != null)
    }

    @Test
    fun `a failing describe is a problem, not an unchanged fingerprint`() {
        val result = Counting { CaptureOutcome.Failed(3) }.cache().get(workspace(), root)
        assertEquals(AdapterDescription.untrackedKeys(), result.keys)
        assertTrue(result.problem!!.contains("3"))
    }

    @Test
    fun `an adapter without describe has every describe key untracked and no problem`() {
        val result = Counting().cache().get(workspace(describe = null), root)
        assertEquals(AdapterDescription.untrackedKeys(), result.keys)
        assertNull(result.problem)
        assertTrue(AdapterDescription.untrackedKeys().values.all { it == AdapterDescription.UNTRACKED })
    }

    @Test
    fun `the cache is hit while the adapter config and inputs are unchanged`() {
        val counting = Counting()
        val cache = counting.cache()
        cache.get(workspace(), root)
        cache.get(workspace(), root)
        assertEquals(1, counting.calls)
    }

    @Test
    fun `a changed adapter config describes again`() {
        val counting = Counting()
        val cache = counting.cache()
        cache.get(workspace(), root)
        cache.get(workspace(run = listOf("run", "--other")), root)
        assertEquals(2, counting.calls)
    }

    @Test
    fun `a tool executable whose mtime changed describes again`() {
        val counting = Counting()
        val cache = counting.cache()
        cache.get(workspace(), root)
        Files.setLastModifiedTime(tool, FileTime.fromMillis(Files.getLastModifiedTime(tool).toMillis() + 5_000))
        counting.output = { CaptureOutcome.Printed(json(version = "0.6.0")) }
        assertEquals("0.6.0", cache.get(workspace(), root).keys["tool.version"])
        assertEquals(2, counting.calls)
    }

    @Test
    fun `a deleted input describes again`() {
        val counting = Counting()
        val cache = counting.cache()
        cache.get(workspace(), root)
        Files.delete(tool)
        cache.get(workspace(), root)
        assertEquals(2, counting.calls)
    }

    @Test
    fun `a completed run refreshes the description`() {
        val counting = Counting()
        val cache = counting.cache()
        cache.get(workspace(), root)
        cache.invalidate()
        cache.get(workspace(), root)
        assertEquals(2, counting.calls)
    }

    @Test
    fun `a failed describe is not cached`() {
        val counting = Counting { CaptureOutcome.Failed(1) }
        val cache = counting.cache()
        cache.get(workspace(), root)
        cache.get(workspace(), root)
        assertEquals(2, counting.calls)
    }
}
