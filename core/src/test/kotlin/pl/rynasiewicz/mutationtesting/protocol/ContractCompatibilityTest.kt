package pl.rynasiewicz.mutationtesting.protocol

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigVersionGuard
import java.nio.file.Files
import java.nio.file.Path
import com.fasterxml.jackson.databind.node.ObjectNode

/** ADR 0032 compatibility: the same assertions the release CI fast tier runs. The N-1 adapter output is frozen under compat/n-minus-1. */
class ContractCompatibilityTest {
    @TempDir
    lateinit var root: Path

    private fun frozenEvents() = javaClass.getResource("/compat/n-minus-1/events.jsonl")!!.readText().lines().filter { it.isNotBlank() }.map(ConfigJson::read)

    // 1. protocol N and N-1 accepted
    @Test
    fun `protocol N and N-1 are accepted, N-1 with a deprecation notice`() {
        assertEquals(ContractCompat.Verdict.Current, ContractCompat.protocol(declared = 2, current = 2))
        val old = ContractCompat.protocol(declared = 1, current = 2)
        assertTrue(old is ContractCompat.Verdict.Deprecated, "$old")
        assertTrue(ContractCompat.protocol(declared = 1, current = 3) is ContractCompat.Verdict.Refused)
        assertTrue(ContractCompat.protocol(declared = 0, current = 1) is ContractCompat.Verdict.Refused)
    }

    @Test
    fun `the frozen N-1 adapter's events validate against the current schema`() {
        frozenEvents().forEach { assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateEvent(it), it.toString()) }
    }

    // 2. additive unknown fields ignored both ways
    @Test
    fun `an unknown field on an event is ignored`() {
        val event = frozenEvents().first().deepCopy<ObjectNode>().put("futureField", "x")
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateEvent(event))
    }

    @Test
    fun `an unknown field in a config is ignored on load`() {
        Files.writeString(root.resolve(ConfigFiles.COMMITTED), """{"configVersion": ${ConfigVersionGuard.CURRENT}, "futureKey": {"a": 1}}""")
        assertTrue(ConfigVersionGuard.check(root.resolve(ConfigFiles.COMMITTED)) is ConfigVersionGuard.Decision.Allowed)
    }

    // 3. old configVersion migrated in memory, never silently written
    @Test
    fun `an older config is migrated in memory and the file is left untouched`() {
        val file = root.resolve(ConfigFiles.COMMITTED)
        val text = """{"configVersion": 1}"""
        Files.writeString(file, text)
        assertEquals(ConfigVersionGuard.Decision.Allowed(2, migratedFrom = 1), ConfigVersionGuard.check(file, current = 2))
        assertEquals(text, Files.readString(file))
        assertTrue(ContractCompat.configVersion(1, 2) is ContractCompat.Verdict.Deprecated)
    }

    // 4. newer config and newer protocol refused with the update message
    @Test
    fun `a newer config and a newer protocol are refused with the update-plugin message`() {
        val file = root.resolve(ConfigFiles.COMMITTED)
        Files.writeString(file, """{"configVersion": 3}""")
        val refused = ConfigVersionGuard.check(file, current = 2) as ConfigVersionGuard.Decision.Refused
        assertTrue(refused.message.contains("update the plugin"), refused.message)
        val proto = ContractCompat.protocol(declared = 3, current = 2) as ContractCompat.Verdict.Refused
        assertTrue(proto.message.contains("update the plugin"), proto.message)
    }

    // 5. report schemaVersion 1 and 2 validate, 3 is rejected
    @Test
    fun `report schemaVersion 1 and 2 validate and 3 is rejected`() {
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateReport(ProtocolFixtures.report("1")))
        assertEquals(emptyList<ProtocolError>(), ProtocolSchema.validateReport(ProtocolFixtures.report("2")))
        assertTrue(ProtocolSchema.validateReport(ProtocolFixtures.report("3")).isNotEmpty())
    }
}
