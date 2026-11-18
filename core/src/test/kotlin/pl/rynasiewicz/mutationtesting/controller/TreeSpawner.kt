package pl.rynasiewicz.mutationtesting.controller

import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path

/**
 * A real adapter stand-in for process-tree tests: `spawn <pidFile>` starts a child JVM that sleeps,
 * writes the child's pid to the file and sleeps itself; `exit <pidFile>` does the same and exits at once;
 * `sleep` just sleeps.
 */
object TreeSpawner {
    private val javaExe: String = ProcessHandle.current().info().command().get()

    /** Only this class and the Kotlin stdlib: the full test classpath is too long for a Windows command line. */
    private val classPath = listOf(TreeSpawner::class.java, Unit::class.java).joinToString(File.pathSeparator) { rootOf(it) }

    /** The directory or jar [type] was loaded from, found through its own `.class` resource. */
    private fun rootOf(type: Class<*>): String {
        val resource = "/" + type.name.replace('.', '/') + ".class"
        val url = type.getResource(resource)!!.toString()
        val location = if (url.startsWith("jar:")) url.removePrefix("jar:").substringBefore("!/") else url.removeSuffix(resource)
        return Path.of(URI(location)).toString()
    }

    fun argv(vararg args: String) = listOf(javaExe, "-cp", classPath, TreeSpawner::class.java.name) + args

    @JvmStatic
    fun main(args: Array<String>) {
        if (args[0] != "sleep") {
            val child = ProcessBuilder(argv("sleep")).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            Files.writeString(Path.of(args[1]), child.pid().toString())
            if (args[0] == "exit") return
        }
        Thread.sleep(600_000)
    }
}
