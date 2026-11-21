package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.NamingPresets
import pl.rynasiewicz.mutationtesting.config.TestFiles

/**
 * How [WizardEquivalenceTest] lines up this repo's hand-written config with the wizard's. Each rule
 * touches one side only, so it cannot hide a difference on the other: the hand additions are dropped
 * from the hand-written side, the extracted adapter path is mapped back to the source tree on the
 * generated side, and only inside adapter argvs.
 */
object EquivalenceNormalisation {
    const val EXTRACTED = "\${workspaceRoot}/.mutation/adapters/dart_mutant"
    const val MUTANT_TARGET = "mutantTarget"
    const val SOURCE_TREE = "tool/mutation/adapters/dart_mutant"

    /** The hand-written `--history` pair; another value is a real difference. */
    val HISTORY = listOf("--history", "tool/mutation/HISTORY.md")

    private val ARGV_KEYS = listOf("prepare", "describe", "listTargets", "listImports", "run", "cleanup")
    private val OS_KEYS = listOf("windows", "unix")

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

    /**
     * [EXTRACTED] becomes [SOURCE_TREE] in every adapter argv, `windows`/`unix` overrides included, nowhere
     * else. The shipped descriptor offers `mutantTarget`; this repo's own config deliberately does not
     * (its installed dart_mutant cannot target one mutant), so that one capability is dropped.
     */
    fun generated(config: JsonNode): ObjectNode {
        val out = config.deepCopy<ObjectNode>()
        for (workspace in out.path("workspaces")) {
            val adapter = workspace["adapter"] as? ObjectNode ?: continue
            (adapter["capabilities"] as? ArrayNode)?.let { caps ->
                val i = (0 until caps.size()).firstOrNull { caps[it].asText() == MUTANT_TARGET }
                if (i != null) caps.remove(i)
            }
            val holders = listOf(adapter) + OS_KEYS.mapNotNull { adapter[it] as? ObjectNode }
            for (holder in holders) {
                for (key in ARGV_KEYS) {
                    val argv = holder[key] as? ArrayNode ?: continue
                    holder.set<JsonNode>(key, argv.arrayNode().also { a -> argv.forEach { a.add(TextNode(it.asText().replace(EXTRACTED, SOURCE_TREE))) } })
                }
            }
        }
        return out
    }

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
