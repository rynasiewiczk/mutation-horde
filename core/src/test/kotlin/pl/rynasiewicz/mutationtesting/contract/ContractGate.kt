package pl.rynasiewicz.mutationtesting.contract

import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Assumptions.assumeTrue
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * Which adapter families an `adapterContractTest` run covers (release spec 12): `-PcontractAdapters=pit,strykerjs`
 * reaches the tests as `mutation.adapters`. Absent or empty means every family, so a local run covers all of them.
 * A family left out is skipped and named, which is not the same as a missing tool.
 *
 * `-PrequireTools=true` (`mutation.requireTools`, release spec 14) turns a missing tool from a skip into a failure, so
 * a CI cell that installed its tools cannot pass by skipping.
 *
 * `-PexpectToolVersions=pitest=1.30.0,dart_mutant=0.5.1` (`mutation.expectToolVersions`): a `describe` naming one of
 * these tools must report that version, so a cell tests the version it claims (release spec 13). Every `describe`
 * checked is appended to `mutation.describeLog` as `<tool>=<version>`; CI reads it to see each expected tool ran.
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

    fun requireTools(property: String? = System.getProperty("mutation.requireTools")): Boolean = property == "true"

    /** A tool the test needs is not there: skipped, or failed when tools are required. Never returns. */
    fun toolMissing(reason: String, required: Boolean = requireTools()): Nothing {
        if (required) fail<Unit>("$reason (mutation.requireTools=true: a missing tool fails)")
        assumeTrue(false, reason)
        error("unreachable")
    }

    /** Continues when [available]; otherwise [toolMissing]. */
    fun requireTool(available: Boolean, reason: () -> String) {
        if (!available) toolMissing(reason())
    }

    fun expectedToolVersions(property: String? = System.getProperty("mutation.expectToolVersions")): Map<String, String> =
        property.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.associate { entry ->
            val (tool, version) = entry.split('=', limit = 2).also { require(it.size == 2 && it.all(String::isNotBlank)) { "not <tool>=<version>: $entry" } }
            tool.trim() to version.trim()
        }

    /**
     * Checks a `describe` document's `tool` against [expected] and logs it to [log]. A document without a tool is
     * left alone: the contract suite decides whether that is allowed.
     */
    fun checkDescribe(
        document: String,
        expected: Map<String, String> = expectedToolVersions(),
        log: Path? = System.getProperty("mutation.describeLog")?.takeIf { it.isNotBlank() }?.let(Path::of),
    ) {
        val tool = runCatching { ConfigJson.read(document)["tool"] }.getOrNull() ?: return
        val name = tool["name"]?.asText() ?: return
        val version = tool["version"]?.asText() ?: return
        checkTool(name, version, expected, log)
    }

    /** [checkDescribe] for a tool already read from a describe document (the wizard's verification shows it). */
    fun checkTool(
        name: String,
        version: String,
        expected: Map<String, String> = expectedToolVersions(),
        log: Path? = System.getProperty("mutation.describeLog")?.takeIf { it.isNotBlank() }?.let(Path::of),
    ) {
        log?.let {
            Files.createDirectories(it.toAbsolutePath().parent)
            Files.writeString(it, "$name=$version\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
        }
        val want = expected[name] ?: return
        if (want != version) fail<Unit>("describe reports $name $version, but this run tests $name $want (mutation.expectToolVersions)")
    }
}
