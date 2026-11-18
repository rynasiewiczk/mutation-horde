package pl.rynasiewicz.mutationtesting.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ParallelJobsCapabilityTest {
    @Test
    fun `the capability parses from parallelJobs`() {
        val adapter = ConfigJson.mapper.readValue("""{"capabilities":["parallelJobs"]}""", Adapter::class.java)
        assertEquals(listOf(Capability.PARALLEL_JOBS), adapter.capabilities)
    }

    @Test
    fun `the schema accepts parallelJobs`(@TempDir dir: Path) {
        Files.writeString(
            dir.resolve(ConfigFiles.COMMITTED),
            """{"configVersion":1,"protocolVersion":1,"workspaces":[{"name":"app","root":".",
               "adapter":{"run":["x"],"capabilities":["parallelJobs"]}}]}""",
        )
        assertEquals(emptyList<LocatedError>(), ConfigLoader.load(dir, emptyList()).errors)
    }

    @Test
    fun `dropping jobs removes the variable element and a bare flag before it`() {
        assertEquals(listOf("run", "--x", "1"), ArgvRules.withoutJobs(listOf("run", "--jobs", "\${jobs}", "--x", "1")))
    }

    @Test
    fun `dropping jobs keeps a value-carrying flag form to its single element`() {
        assertEquals(listOf("run", "a"), ArgvRules.withoutJobs(listOf("run", "--jobs=\${jobs}", "a")))
    }

    @Test
    fun `an escaped jobs reference is not a reference`() {
        assertEquals(listOf("run", "\$\${jobs}"), ArgvRules.withoutJobs(listOf("run", "\$\${jobs}")))
    }
}
