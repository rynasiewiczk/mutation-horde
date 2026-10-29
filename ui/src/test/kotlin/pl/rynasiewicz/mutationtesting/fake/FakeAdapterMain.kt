package pl.rynasiewicz.mutationtesting.fake

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.system.exitProcess

/**
 * A fake adapter driven by a scenario file, run as its own JVM so the controller drives a real
 * process tree with no shell. Arguments: `<scenario> <command> [eventsFile]`, where the scenario maps
 * each command (`prepare`, `listTargets`, `run`, `cleanup`) to a list of one-key steps:
 * `emit` (an event, to stdout after `prefix` or appended to the events file when `channel` is `file`),
 * `print` (a plain stdout line), `write` (`path`, `content`: a file relative to the working directory),
 * `spawn` (a chain of that many descendant processes, each writing its pid to `pids`), `hang` and `exit`.
 */
fun main(args: Array<String>) {
    if (args[0] == CHILD) return child(args[1].toInt(), Path.of(args[2]))
    val scenario = ObjectMapper().readTree(File(args[0]))
    val eventsFile = args.getOrNull(2)?.let(Path::of)
    val prefix = scenario.path("prefix").asText("")
    val toFile = scenario.path("channel").asText() == "file"
    for (step in scenario.path(args[1])) {
        val (kind, value) = step.properties().first()
        when (kind) {
            "emit" -> if (toFile) {
                Files.writeString(eventsFile!!, value.toString() + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            } else {
                println(prefix + value)
            }
            "print" -> println(value.asText())
            "write" -> write(Path.of(value["path"].asText()), value["content"])
            "spawn" -> spawn(value.asInt(), Path.of(scenario.path("pids").asText("pids.txt")))
            "hang" -> Thread.sleep(Long.MAX_VALUE)
            "exit" -> {
                System.out.flush()
                exitProcess(value.asInt())
            }
        }
        System.out.flush()
    }
}

private const val CHILD = "--child"

private fun write(path: Path, content: JsonNode) {
    path.toAbsolutePath().parent?.let(Files::createDirectories)
    Files.writeString(path, if (content.isTextual) content.asText() else content.toString())
}

/** Starts a chain of [depth] descendants and returns once all of them have recorded their pid. */
private fun spawn(depth: Int, pids: Path) {
    startChild(depth, pids)
    while (!Files.exists(pids) || Files.readAllLines(pids).count { it.isNotBlank() } < depth) Thread.sleep(POLL_MILLIS)
}

private fun startChild(depth: Int, pids: Path) {
    val java = ProcessHandle.current().info().command().get()
    val main = "pl.rynasiewicz.mutationtesting.fake.FakeAdapterMainKt"
    ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), main, CHILD, depth.toString(), pids.toAbsolutePath().toString())
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
}

private fun child(depth: Int, pids: Path) {
    if (depth > 1) startChild(depth - 1, pids)
    synchronized(CHILD) {
        Files.writeString(pids, "${ProcessHandle.current().pid()}\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
    }
    Thread.sleep(Long.MAX_VALUE)
}

private const val POLL_MILLIS = 20L
