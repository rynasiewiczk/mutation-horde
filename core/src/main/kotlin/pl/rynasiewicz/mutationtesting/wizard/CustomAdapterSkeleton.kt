package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.node.ObjectNode
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.config.ConfigSchema
import pl.rynasiewicz.mutationtesting.config.ConfigVersionGuard
import pl.rynasiewicz.mutationtesting.release.DocsLinks
import java.nio.file.Path

/** A custom-adapter workspace to finish by hand, and the guide the wizard links beside it. */
data class CustomSkeleton(val workspace: ObjectNode, val guide: String)

/**
 * The fallback when no bundled adapter fits: `describe` and `run` are left empty so that, opened in
 * the editor, the schema's argv `minItems` errors name what is missing. It mutates in place, the
 * safe assumption for an unknown tool: the controller snapshots and restores the target files.
 */
object CustomAdapterSkeleton {
    /** The adapter-authoring guide of the release this build is (release spec 20). */
    val AUTHORING_GUIDE: String get() = DocsLinks.resolve(DocsLinks.ADAPTER_AUTHORING)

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

    const val NAME_EMPTY = "Enter a workspace name."
    const val ROOT_OUTSIDE = "The root must be inside the project. Use a path relative to the project, such as \"tools/mytool\"."

    /** Every reason [name] and [root] cannot be added, in form order; empty when both are fine. */
    fun validate(name: String, root: String, existingNames: Collection<String>, projectRoot: Path): List<String> {
        val reasons = mutableListOf<String>()
        val trimmed = name.trim()
        when {
            trimmed.isEmpty() -> reasons += NAME_EMPTY
            trimmed in existingNames -> reasons += "A workspace named \"$trimmed\" already exists. Choose another name."
        }
        if (!insideProject(root.trim().ifEmpty { "." }, projectRoot)) reasons += ROOT_OUTSIDE
        return reasons
    }

    private fun insideProject(root: String, projectRoot: Path): Boolean = try {
        val base = projectRoot.toAbsolutePath().normalize()
        base.resolve(root).toAbsolutePath().normalize().startsWith(base)
    } catch (_: java.nio.file.InvalidPathException) {
        false
    }

    /**
     * The adapter keys left to fill by hand: those the schema rejects in a freshly generated
     * skeleton, so the list follows [create] rather than being restated here.
     */
    fun keysToFill(): List<String> {
        val workspace = create("custom", ".").workspace
        val config = ConfigJson.mapper.createObjectNode().put("configVersion", ConfigVersionGuard.CURRENT).put("protocolVersion", 1)
            .also { it.putArray("workspaces").add(workspace) }
        val prefix = "/workspaces/0/adapter/"
        val failing = ConfigSchema.validate(config).map { it.pointer }.filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix).substringBefore('/') }.toSet()
        return workspace["adapter"].fieldNames().asSequence().filter { it in failing }.toList()
    }

    /** The notification shown after Finish for workspace [name]. */
    fun finishNotice(name: String, keys: List<String> = keysToFill()): String =
        "Custom workspace \"$name\" was written to the config file, which is now open. " +
            "Fill in ${keys.joinToString(", ") { "adapter.$it" }} before running."
}
