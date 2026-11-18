package pl.rynasiewicz.mutationtesting.controller

import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/** Splits text arriving in arbitrary chunks into lines, without their `\n` or `\r\n`. */
class LineSplitter(private val onLine: (String) -> Unit) {
    private val pending = StringBuilder()

    fun feed(chunk: String) {
        pending.append(chunk)
        while (true) {
            val end = pending.indexOf("\n")
            if (end < 0) return
            onLine(pending.substring(0, end).removeSuffix("\r"))
            pending.delete(0, end + 1)
        }
    }

    /** The process exited: a last line without a newline still counts. */
    fun finish() {
        if (pending.isNotEmpty()) onLine(pending.toString().removeSuffix("\r"))
        pending.clear()
    }
}

/**
 * Reads a command's stdout: a line starting with [prefix] is an event, any other line is tool output,
 * shown in the output pane unless a [noisePatterns] regex matches it. With no [prefix] every line is output.
 */
class StdoutEventReader(private val prefix: String?, noisePatterns: List<String>, private val listener: EventListener) {
    private val noise = noisePatterns.map(::Regex)
    private val decoder = EventDecoder(listener)
    private val lines = LineSplitter(::line)

    fun feed(chunk: String) = lines.feed(chunk)

    fun finish() = lines.finish()

    private fun line(line: String) = when {
        prefix != null && line.startsWith(prefix) -> decoder.decode(line.removePrefix(prefix))
        noise.none { it.containsMatchIn(line) } -> listener.output(line)
        else -> Unit
    }
}

/**
 * Tails `${eventsFile}`: each [poll] decodes the lines completed since the last one and leaves a
 * partly written last line for later. [drain] runs once after the process exited, so the last
 * events are not lost, and takes a final line even without its newline.
 */
class FileEventReader(private val file: Path, listener: EventListener) {
    private val decoder = EventDecoder(listener)
    private val lines = LineSplitter { if (it.isNotBlank()) decoder.decode(it) }
    private var offset = 0L

    fun poll() {
        val bytes = unread()
        // Only whole lines are decoded, so a UTF-8 sequence is never split; the rest waits for its newline.
        val lastNewline = bytes.lastIndexOf('\n'.code.toByte())
        if (lastNewline < 0) return
        lines.feed(String(bytes, 0, lastNewline + 1, StandardCharsets.UTF_8))
        offset += lastNewline + 1
    }

    fun drain() {
        val bytes = unread()
        lines.feed(String(bytes, StandardCharsets.UTF_8))
        offset += bytes.size
        lines.finish()
    }

    private fun unread(): ByteArray {
        if (!Files.exists(file)) return ByteArray(0)
        RandomAccessFile(file.toFile(), "r").use { raf ->
            val length = raf.length()
            if (length <= offset) return ByteArray(0)
            val bytes = ByteArray((length - offset).toInt())
            raf.seek(offset)
            raf.readFully(bytes)
            return bytes
        }
    }
}
