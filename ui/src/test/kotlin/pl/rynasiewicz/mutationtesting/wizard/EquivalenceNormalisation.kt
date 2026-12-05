package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.NamingPresets
import pl.rynasiewicz.mutationtesting.config.TestFiles

/**
 * How [WizardEquivalenceTest] lines up this repo's hand-written config with the wizard's. Each rule
 * touches one side only, so it cannot hide a difference on the other: the hand additions are dropped
 * from the hand-written side.
 */
object EquivalenceNormalisation {
    /** The hand-written `--history` pair; another value is a real difference. */
    val HISTORY = listOf("--history", "tool/mutation/HISTORY.md")

    /** Drops `prompts`, `output.noisePatterns`, `storage.keepRuns`/`keepDays` and the exact [HISTORY] pair from `adapter.run`. */
    fun handWritten(config: JsonNode): ObjectNode {
        val out = config.deepCopy<ObjectNode>()
        for (workspace in out.path("workspaces")) {
            workspace as ObjectNode
            workspace.remove("prompts")
            (workspace["storage"] as? ObjectNode)?.let { storage ->
                storage.remove("keepRuns")
                storage.remove("keepDays")
            }
            (workspace["output"] as? ObjectNode)?.let { output ->
                output.remove("noisePatterns")
                if (output.isEmpty) workspace.remove("output")
            }
            (workspace["adapter"]?.get("run") as? ArrayNode)?.let { run ->
                val i = (0 until run.size() - 1).firstOrNull { run[it].asText() == HISTORY[0] && run[it + 1].asText() == HISTORY[1] }
                if (i != null) repeat(2) { run.remove(i) }
            }
        }
        return out
    }

    /** The generated side is compared as written: this repo's config points at the extracted adapter and offers every descriptor capability. */
    fun generated(config: JsonNode): ObjectNode = config.deepCopy()

    /**
     * When one side names a naming `preset` and the other lists `naming`, the preset is replaced by the
     * naming it resolves to. Two presets are left for the diff to compare as written, and a side with
     * both is left alone, so neither can be hidden by resolving.
     */
    fun reconcileNaming(expected: ObjectNode, actual: ObjectNode) {
        expected.path("workspaces").zip(actual.path("workspaces")).forEach { (e, a) ->
            val et = e["tests"] as? ObjectNode ?: return@forEach
            val at = a["tests"] as? ObjectNode ?: return@forEach
            when {
                at.has("preset") && !at.has("naming") && et.has("naming") && !et.has("preset") -> resolve(at)
                et.has("preset") && !et.has("naming") && at.has("naming") && !at.has("preset") -> resolve(et)
            }
        }
    }

    private fun resolve(tests: ObjectNode) {
        val naming = NamingPresets.naming(ConfigJson.mapper.treeToValue(tests, TestFiles::class.java))
        tests.remove("preset")
        tests.set<JsonNode>("naming", ConfigJson.mapper.valueToTree(naming))
    }
}
