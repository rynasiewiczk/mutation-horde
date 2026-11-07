package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.node.ObjectNode
import pl.rynasiewicz.mutationtesting.config.ConfigJson

/** A custom-adapter workspace to finish by hand, and the guide the wizard links beside it. */
data class CustomSkeleton(val workspace: ObjectNode, val guide: String)

/**
 * The fallback when no bundled adapter fits: `describe` and `run` are left empty so that, opened in
 * the editor, the schema's argv `minItems` errors name what is missing. It mutates in place, the
 * safe assumption for an unknown tool: the controller snapshots and restores the target files.
 */
object CustomAdapterSkeleton {
    const val AUTHORING_GUIDE = "https://github.com/rynasiewiecz/mutation-test-runner/blob/main/docs/adapter-authoring.md"

    fun create(name: String, root: String): CustomSkeleton {
        val workspace = ConfigJson.mapper.createObjectNode().put("name", name).put("root", root)
        workspace.putObject("adapter").also { adapter ->
            adapter.putArray("describe")
            adapter.putArray("run")
            adapter.put("events", "stdout")
            adapter.put("mutatesInPlace", true)
            adapter.putArray("capabilities")
        }
        return CustomSkeleton(workspace, AUTHORING_GUIDE)
    }
}
