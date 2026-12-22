package pl.rynasiewicz.mutationtesting.release

/**
 * Plain SemVer `x.y.z[-pre]`. Releases come from a `v` tag; local builds are `x.y.z-dev.<shortsha>` and are
 * never uploaded. The old `x.y.z+w` build suffix is refused.
 */
data class PluginVersion(val major: Int, val minor: Int, val patch: Int, val preRelease: String? = null) {
    fun dev(shortSha: String): PluginVersion = copy(preRelease = "dev.$shortSha")

    override fun toString(): String = "$major.$minor.$patch" + (preRelease?.let { "-$it" } ?: "")

    companion object {
        private val FORMAT = Regex("""(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z]+(?:\.[0-9A-Za-z]+)*))?""")

        fun parse(text: String): PluginVersion {
            require(!text.contains('+')) { "Plugin version '$text' uses the removed +w build suffix; use plain SemVer x.y.z[-pre]" }
            val m = FORMAT.matchEntire(text)
                ?: throw IllegalArgumentException("Plugin version '$text' does not match x.y.z[-pre] (e.g. 1.0.0, 1.1.0-beta.2)")
            val (x, y, z, pre) = m.destructured
            return PluginVersion(x.toInt(), y.toInt(), z.toInt(), pre.ifEmpty { null })
        }
    }
}

/**
 * A release tag `vX.Y.Z` (stable channel, [channel] null) or `vX.Y.Z-beta.N` (the custom `beta` channel); any other
 * pre-release suffix is refused, so a tag publishes to exactly one channel.
 */
data class ReleaseTag(val version: PluginVersion, val channel: String?) {
    companion object {
        private val BETA = Regex("""beta\.\d+""")

        fun parse(tag: String): ReleaseTag {
            require(tag.startsWith("v")) { "Release tag '$tag' must start with v (e.g. v1.0.0)" }
            val version = PluginVersion.parse(tag.removePrefix("v"))
            val pre = version.preRelease
            require(pre == null || !pre.startsWith("dev")) { "Release tag '$tag' is a dev version; dev builds are never released" }
            require(pre == null || BETA.matches(pre)) { "Release tag '$tag': the only pre-release tag is vX.Y.Z-beta.N" }
            return ReleaseTag(version, pre?.let { "beta" })
        }
    }
}
