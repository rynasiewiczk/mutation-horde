package pl.rynasiewicz.mutationtesting.contract

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.opentest4j.AssertionFailedError
import org.opentest4j.TestAbortedException
import java.nio.file.Files
import java.nio.file.Path
import pl.rynasiewicz.mutationtesting.wizard.AdapterDescriptors

class ContractGateTest {
    @Test
    fun `no selection means every family`() {
        assertEquals(ContractGate.FAMILIES, ContractGate.selected(null))
        assertEquals(ContractGate.FAMILIES, ContractGate.selected(" , "))
    }

    @Test
    fun `a selection keeps only the named families`() {
        assertEquals(setOf("pit", "strykerjs"), ContractGate.selected("pit, strykerjs"))
    }

    @Test
    fun `an unknown family is an error, not an empty run`() {
        assertThrows<IllegalArgumentException> { ContractGate.selected("pit,stryker") }
    }

    @Test
    fun `every bundled descriptor belongs to a family and every family has a descriptor`() {
        val families = AdapterDescriptors.bundled().map { ContractGate.familyOf(it.id) }.toSet()
        assertEquals(ContractGate.FAMILIES, families)
    }

    @Test
    fun `a missing tool skips by default and fails when tools are required`() {
        assertThrows<TestAbortedException> { ContractGate.toolMissing("dotnet is not installed", required = false) }
        val failed = assertThrows<AssertionFailedError> { ContractGate.toolMissing("dotnet is not installed", required = true) }
        assertEquals(true, "dotnet is not installed" in failed.message!!)
        assertEquals(true, ContractGate.requireTools("true"))
        assertEquals(false, ContractGate.requireTools(null))
    }

    @Test
    fun `expected tool versions parse as tool=version pairs`() {
        assertEquals(mapOf("pitest" to "1.30.0", "@stryker-mutator/core" to "10.1.1"), ContractGate.expectedToolVersions("pitest=1.30.0, @stryker-mutator/core=10.1.1"))
        assertEquals(emptyMap<String, String>(), ContractGate.expectedToolVersions(null))
        assertThrows<IllegalArgumentException> { ContractGate.expectedToolVersions("pitest") }
    }

    @Test
    fun `describe must report the version under test and is logged either way`(@TempDir dir: Path) {
        val log = dir.resolve("describe.log")
        val doc = """{"adapter":{"id":"pit","version":"1.1.4"},"tool":{"name":"pitest","version":"1.30.1"}}"""
        ContractGate.checkDescribe(doc, mapOf("pitest" to "1.30.1"), log)
        ContractGate.checkDescribe(doc, mapOf("dart_mutant" to "0.5.1"), log)
        assertThrows<AssertionFailedError> { ContractGate.checkDescribe(doc, mapOf("pitest" to "1.30.0"), log) }
        assertEquals(listOf("pitest=1.30.1", "pitest=1.30.1", "pitest=1.30.1"), Files.readAllLines(log))
        ContractGate.checkDescribe("""{"adapter":{"id":"x","version":"1"}}""", mapOf("pitest" to "1.30.0"), log)
    }
}
