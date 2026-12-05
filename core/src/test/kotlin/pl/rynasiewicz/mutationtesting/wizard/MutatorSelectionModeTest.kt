package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import pl.rynasiewicz.mutationtesting.config.ConfigJson

class MutatorSelectionModeTest {
    private fun bundledText(id: String) =
        javaClass.getResource("${AdapterDescriptors.RESOURCE_ROOT}/$id.json")!!.readText()

    @ParameterizedTest
    @CsvSource("dart_mutant,PRE_TEST_FILTER", "pit-gradle,GENERATION", "pit-maven,GENERATION", "stryker-net,PRE_TEST_FILTER", "strykerjs-js,PRE_TEST_FILTER", "strykerjs-ts,PRE_TEST_FILTER")
    fun `each bundled descriptor declares how it honours a mutator selection`(id: String, mode: MutatorSelectionMode) {
        val loaded = AdapterDescriptors.parse(bundledText(id))
        assertTrue(loaded is DescriptorLoad.Ok, loaded.toString())
        assertEquals(mode, (loaded as DescriptorLoad.Ok).descriptor.mutatorSelection)
    }

    @Test
    fun `a descriptor with the capability and no declared mode is invalid`() {
        val tree = ConfigJson.read(bundledText("dart_mutant")) as ObjectNode
        tree.remove("mutatorSelection")
        assertTrue(AdapterDescriptors.parse(tree) is DescriptorLoad.Invalid)
    }

    @Test
    fun `an unknown mode is invalid`() {
        val tree = ConfigJson.read(bundledText("dart_mutant")) as ObjectNode
        tree.put("mutatorSelection", "after-the-fact")
        assertTrue(AdapterDescriptors.parse(tree) is DescriptorLoad.Invalid)
    }

    @Test
    fun `a mode without the capability is invalid`() {
        val tree = ConfigJson.read(bundledText("dart_mutant")) as ObjectNode
        val capabilities = tree["workspace"]["adapter"]["capabilities"] as com.fasterxml.jackson.databind.node.ArrayNode
        val kept = capabilities.filter { it.asText() != "mutatorSelection" }
        capabilities.removeAll()
        kept.forEach(capabilities::add)
        assertTrue(AdapterDescriptors.parse(tree) is DescriptorLoad.Invalid)
    }
}
