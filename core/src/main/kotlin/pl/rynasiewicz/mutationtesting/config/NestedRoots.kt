package pl.rynasiewicz.mutationtesting.config

/**
 * Tells each workspace which other workspace roots sit inside its own (a Dart app inside a C#
 * solution root), so its adapter can leave those trees alone. Roots are the config's forward-slash
 * project-relative paths, `.` for the project itself.
 */
object NestedRoots {
    fun assign(config: MutationConfig): MutationConfig {
        val workspaces = config.workspaces ?: return config
        return config.copy(
            workspaces = workspaces.map { outer ->
                val root = normalize(outer.root)
                outer.copy(nestedRoots = workspaces.mapNotNull { inner -> inside(root, normalize(inner.root)) }.distinct().sorted())
            },
        )
    }

    private fun normalize(root: String?) = root.orEmpty().trim('/').removePrefix("./").let { if (it == ".") "" else it }

    private fun inside(outer: String, inner: String): String? = when {
        inner == outer -> null
        outer.isEmpty() -> inner
        inner.startsWith("$outer/") -> inner.removePrefix("$outer/")
        else -> null
    }
}
