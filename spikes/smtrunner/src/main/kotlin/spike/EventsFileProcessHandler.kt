package spike

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.KillableColoredProcessHandler
import com.intellij.execution.process.ProcessOutputTypes
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets

/**
 * Tails the adapter's events file (JSON Lines) into the console as [EventsConverter.PREFIX] lines,
 * on the SYSTEM channel so they never merge with partial stdout lines. The file is drained once
 * more before termination is reported, so the last events reach the tree before it closes.
 */
class EventsFileProcessHandler(command: GeneralCommandLine, private val eventsFile: File) :
    KillableColoredProcessHandler(command) {

    private val lock = Any()
    private var offset = 0L
    private var partial = ByteArray(0)

    @Volatile
    private var tailing = true

    override fun startNotify() {
        super.startNotify()
        executeTask {
            while (tailing) {
                drain()
                Thread.sleep(POLL_MS)
            }
        }
    }

    override fun notifyProcessTerminated(exitCode: Int) {
        tailing = false
        drain()
        super.notifyProcessTerminated(exitCode)
    }

    private fun drain() = synchronized(lock) {
        if (!eventsFile.exists()) return
        RandomAccessFile(eventsFile, "r").use { raf ->
            // The adapter truncates the file at start; restart from 0 if it shrank.
            if (raf.length() < offset) offset = 0
            if (raf.length() == offset) return
            val chunk = ByteArray((raf.length() - offset).toInt())
            raf.seek(offset)
            raf.readFully(chunk)
            offset += chunk.size
            val bytes = partial + chunk
            val lastNewline = bytes.lastIndexOf('\n'.code.toByte())
            if (lastNewline < 0) {
                partial = bytes
                return
            }
            partial = bytes.copyOfRange(lastNewline + 1, bytes.size)
            String(bytes, 0, lastNewline, StandardCharsets.UTF_8).lineSequence()
                .map { it.trimEnd('\r') }.filter { it.isNotBlank() }
                .forEach { notifyTextAvailable("${EventsConverter.PREFIX}$it\n", ProcessOutputTypes.SYSTEM) }
        }
    }

    private companion object {
        const val POLL_MS = 50L
    }
}
