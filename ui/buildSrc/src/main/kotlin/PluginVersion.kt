import java.io.File

/** The plugin version, `x.y.z+w`. Builds bump `z`; `x`, `y` and `w` are edited by hand. */
data class PluginVersion(val major: Int, val minor: Int, val patch: Int, val build: Int) {
    fun bumpPatch(): PluginVersion = copy(patch = patch + 1)

    override fun toString(): String = "$major.$minor.$patch+$build"

    companion object {
        const val PROPERTY = "pluginVersion"
        private val FORMAT = Regex("""(\d+)\.(\d+)\.(\d+)\+(\d+)""")
        private val LINE = Regex("""(?m)^$PROPERTY=(.*)$""")

        fun parse(text: String): PluginVersion {
            val m = FORMAT.matchEntire(text)
                ?: throw IllegalArgumentException("Plugin version '$text' does not match x.y.z+w (e.g. 0.4.1+0)")
            val (x, y, z, w) = m.destructured
            return PluginVersion(x.toInt(), y.toInt(), z.toInt(), w.toInt())
        }

        fun readFromFile(file: File): PluginVersion {
            val m = LINE.find(file.readText())
                ?: throw IllegalArgumentException("No $PROPERTY=x.y.z+w line in ${file.name}")
            return parse(m.groupValues[1].trimEnd('\r'))
        }

        /** Increments `z` in [file] and returns the new version; other lines are left as they are. */
        fun bumpInFile(file: File): PluginVersion {
            val next = readFromFile(file).bumpPatch()
            val text = file.readText()
            val eol = if (LINE.find(text)!!.groupValues[1].endsWith('\r')) "\r" else ""
            file.writeText(LINE.replace(text) { "$PROPERTY=$next$eol" })
            return next
        }
    }
}
