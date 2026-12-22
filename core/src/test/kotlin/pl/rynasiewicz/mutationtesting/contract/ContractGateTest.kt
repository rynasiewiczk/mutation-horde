package pl.rynasiewicz.mutationtesting.contract

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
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
}
