package pl.rynasiewicz.mutationtesting.contract

import org.junit.jupiter.api.Assumptions.assumeTrue

/**
 * Which adapter families an `adapterContractTest` run covers (release spec 12): `-PcontractAdapters=pit,strykerjs`
 * reaches the tests as `mutation.adapters`. Absent or empty means every family, so a local run covers all of them.
 * A family left out is skipped and named, which is not the same as a missing tool.
 */
object ContractGate {
    /** The adapter families, as `-PcontractAdapters` names them. */
    val FAMILIES = setOf("pit", "dart_mutant", "stryker-net", "strykerjs")

    fun selected(property: String? = System.getProperty("mutation.adapters")): Set<String> {
        val names = property.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val unknown = names - FAMILIES
        require(unknown.isEmpty()) { "mutation.adapters names unknown families $unknown; known: $FAMILIES" }
        return names.ifEmpty { FAMILIES }
    }

    /** The family of a bundled descriptor id: `pit-gradle` and `pit-maven` are `pit`, `strykerjs-ts` is `strykerjs`. */
    fun familyOf(descriptorId: String): String = when {
        descriptorId.startsWith("pit-") -> "pit"
        descriptorId.startsWith("strykerjs-") -> "strykerjs"
        else -> descriptorId.also { require(it in FAMILIES) { "no adapter family for descriptor $it" } }
    }

    /** Skips the calling test unless [family] is selected. */
    fun assumeSelected(family: String) {
        require(family in FAMILIES) { "unknown adapter family $family" }
        val selected = selected()
        assumeTrue(family in selected) { "adapter family $family not selected (mutation.adapters=${selected.sorted().joinToString(",")})" }
    }
}
