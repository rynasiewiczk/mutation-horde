package pl.rynasiewicz.mutationtesting.update

import java.nio.file.Path

private val ZIP_NAME = Regex("""dart-mutation-testing-(\d+(?:\.\d+)*)\.zip""")

/** This plugin's Gradle project, relative to the app root. */
const val PLUGIN_DIR = "tool/mutation/ui"

/** Where `./gradlew buildPlugin` puts the zip, relative to the app root. */
const val DISTRIBUTIONS_DIR = "$PLUGIN_DIR/build/distributions"

/** The zip named in the settings, else the build folder to pick the newest zip from. */
fun pluginZipSource(pluginZip: String, appRoot: Path): Path =
    if (pluginZip.isNotBlank()) Path.of(pluginZip.trim()) else appRoot.resolve(DISTRIBUTIONS_DIR)

/** The plugin zip with the highest version among [names], compared numerically; null when there is none. */
fun newestPluginZip(names: List<String>): String? = names
    .mapNotNull { name -> ZIP_NAME.matchEntire(name)?.let { name to it.groupValues[1].split('.').map(String::toInt) } }
    .maxWithOrNull { a, b -> compareVersions(a.second, b.second) }
    ?.first

private fun compareVersions(a: List<Int>, b: List<Int>): Int {
    for (i in 0 until maxOf(a.size, b.size)) {
        val c = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
        if (c != 0) return c
    }
    return 0
}
