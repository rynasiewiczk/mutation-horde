package pl.rynasiewicz.mutationtesting.controller

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.protocol.ProtocolFixtures
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

class RecordingObserver : RunObserver {
    val events = mutableListOf<AdapterEvent>()
    val output = mutableListOf<String>()
    val warnings = mutableListOf<String>()
    val commandLines = mutableListOf<String>()

    @Synchronized override fun commandLine(line: String) {
        commandLines += line
    }

    @Synchronized override fun event(event: AdapterEvent) {
        events += event
    }

    @Synchronized override fun output(line: String) {
        output += line
    }

    @Synchronized override fun warning(message: String) {
        warnings += message
    }
}

class EventReadersTest {
    private fun decodeTested(verdict: String?): Pair<List<AdapterEvent>, List<String>> {
        val observer = RecordingObserver()
        val mutant = ProtocolFixtures.mutant("1", 1, "Killed").also { if (verdict != null) it.put("auditVerdict", verdict).put("auditIgnore", "lib/a.dart:3") }
        EventDecoder(observer).decode(ProtocolFixtures.mutantTested(mutant).toString())
        return observer.events to observer.warnings
    }

    private fun tested(events: List<AdapterEvent>) = (events.single() as AdapterEvent.MutantTested).mutant.mutant

    @Test
    fun `each audit verdict is parsed with its ignore id`() {
        AuditVerdict.entries.forEach { v ->
            val (events, warnings) = decodeTested(v.name)
            assertEquals(emptyList<String>(), warnings)
            assertEquals(v, tested(events).auditVerdict(audit = true))
            assertEquals("lib/a.dart:3", tested(events).auditIgnore)
        }
    }

    @Test
    fun `an event without a verdict has none, so the reason text is the fallback`() {
        assertNull(tested(decodeTested(null).first).auditVerdict(audit = true))
    }

    @Test
    fun `an unknown verdict is accepted and read as inconclusive`() {
        val (events, warnings) = decodeTested("probablyFine")
        assertEquals(emptyList<String>(), warnings)
        assertEquals(AuditVerdict.inconclusive, tested(events).auditVerdict(audit = true))
        assertTrue(tested(events).unknownAuditVerdict)
    }

    @Test
    fun `a verdict outside an audit run is ignored`() {
        assertNull(tested(decodeTested("noLongerNeeded").first).auditVerdict(audit = false))
    }

    private val prefix = "@@mutation "
    private val tested = ProtocolFixtures.mutantTested(ProtocolFixtures.mutant("1", 1, "Killed")).toString()
    private val finished = ProtocolFixtures.runFinished("report.json").toString()

    @TempDir
    lateinit var dir: Path

    @Test
    fun `stdout events are parsed into the domain model`() {
        val observer = RecordingObserver()
        val plan = ProtocolFixtures.planReady(ProtocolFixtures.mutant("1", 1, "Killed")).toString()
        StdoutEventReader(prefix, emptyList(), observer).apply {
            feed("$prefix$plan\n$prefix{\"type\":\"mutantStarted\",\"id\":\"1\"}\n$prefix$tested\n$prefix$finished\n")
            finish()
        }
        val (p, s, t, f) = observer.events
        assertEquals(MutantStatus.Pending, (p as AdapterEvent.PlanReady).mutants.single().mutant.status)
        assertEquals(AdapterEvent.MutantStarted("1"), s)
        t as AdapterEvent.MutantTested
        assertEquals(ProtocolFixtures.FILE, t.mutant.file)
        assertEquals(MutantStatus.Killed, t.mutant.mutant.status)
        assertEquals(Location(Position(1, 1), Position(1, 4)), t.mutant.mutant.location)
        assertEquals(AdapterEvent.RunFinished("report.json"), f)
    }

    @Test
    fun `a line split across reads is joined`() {
        val observer = RecordingObserver()
        val reader = StdoutEventReader(prefix, emptyList(), observer)
        val line = "$prefix$tested\n"
        line.chunked(7).forEach(reader::feed)
        assertEquals(1, observer.events.size)
    }

    @Test
    fun `CRLF endings are handled`() {
        val observer = RecordingObserver()
        StdoutEventReader(prefix, emptyList(), observer).feed("$prefix$tested\r\nplain\r\n")
        assertEquals(1, observer.events.size)
        assertEquals(listOf("plain"), observer.output)
    }

    @Test
    fun `interleaved tool output goes to the pane after noise patterns`() {
        val observer = RecordingObserver()
        StdoutEventReader(prefix, listOf("^\\s*│"), observer).feed("compiling\n$prefix$tested\n │ banner\ndone\n")
        assertEquals(listOf("compiling", "done"), observer.output)
        assertEquals(1, observer.events.size)
    }

    @Test
    fun `a prefixed line with invalid JSON is logged and the run continues`() {
        val observer = RecordingObserver()
        StdoutEventReader(prefix, emptyList(), observer).feed("$prefix{broken\n$prefix$tested\n")
        assertEquals(1, observer.warnings.size)
        assertEquals(1, observer.events.size)
    }

    @Test
    fun `a warning event is parsed with its message and source`() {
        val observer = RecordingObserver()
        val warning = ProtocolFixtures.warning("stale ignore", "mutation-ignore.json#0")
        StdoutEventReader(prefix, emptyList(), observer).feed("$prefix$warning\n$prefix$finished\n")
        assertEquals(AdapterEvent.Warning("stale ignore", "mutation-ignore.json#0"), observer.events.first())
        assertTrue(observer.warnings.isEmpty())
    }

    @Test
    fun `a flakyTests event is parsed with its names in order`() {
        val observer = RecordingObserver()
        StdoutEventReader(prefix, emptyList(), observer).feed("$prefix${ProtocolFixtures.flakyTests("b", "a")}\n$prefix$finished\n")
        assertEquals(AdapterEvent.FlakyTests(listOf("b", "a")), observer.events.first())
        assertTrue(observer.warnings.isEmpty())
    }

    @Test
    fun `an adapter that sends no warning events still finishes cleanly`() {
        val observer = RecordingObserver()
        StdoutEventReader(prefix, emptyList(), observer).feed("$prefix$tested\n$prefix$finished\n")
        assertTrue(observer.events.none { it is AdapterEvent.Warning })
        assertTrue(observer.warnings.isEmpty())
    }

    @Test
    fun `runFinished carries the unaudited count, and is null without it`() {
        val with = RecordingObserver()
        StdoutEventReader(prefix, emptyList(), with).feed("$prefix" + ProtocolFixtures.runFinished("r.json").put("unaudited", 3) + "\n")
        assertEquals(3, (with.events.single() as AdapterEvent.RunFinished).unaudited)
        val without = RecordingObserver()
        StdoutEventReader(prefix, emptyList(), without).feed("$prefix$finished\n")
        assertNull((without.events.single() as AdapterEvent.RunFinished).unaudited)
    }

    @Test
    fun `an unknown event type is logged and ignored`() {
        val observer = RecordingObserver()
        StdoutEventReader(prefix, emptyList(), observer).feed("$prefix{\"type\":\"heartbeat\"}\n$prefix$tested\n")
        assertTrue(observer.warnings.single().contains("heartbeat"))
        assertEquals(1, observer.events.size)
    }

    @Test
    fun `a missing trailing newline at exit still gives the last event`() {
        val observer = RecordingObserver()
        StdoutEventReader(prefix, emptyList(), observer).apply {
            feed("$prefix$finished")
            assertEquals(0, observer.events.size)
            finish()
        }
        assertEquals(1, observer.events.size)
    }

    @Test
    fun `events after runFinished are ignored with a warning`() {
        val observer = RecordingObserver()
        StdoutEventReader(prefix, emptyList(), observer).feed("$prefix$finished\n$prefix$tested\n")
        assertEquals(1, observer.events.size)
        assertTrue(observer.warnings.single().contains("after runFinished"))
    }

    @Test
    fun `the file reader tails the file and waits for a partial last line`() {
        val file = dir.resolve("events.ndjson")
        val observer = RecordingObserver()
        val reader = FileEventReader(file, observer)
        reader.poll()
        Files.writeString(file, "$tested\n" + finished.take(10))
        reader.poll()
        assertEquals(1, observer.events.size)
        Files.writeString(file, finished.drop(10) + "\n", StandardOpenOption.APPEND)
        reader.poll()
        assertEquals(2, observer.events.size)
    }

    @Test
    fun `the file reader drains after exit, including a last line without its newline`() {
        val file = dir.resolve("events.ndjson")
        val observer = RecordingObserver()
        val reader = FileEventReader(file, observer)
        Files.writeString(file, "$tested\n$finished")
        reader.drain()
        assertEquals(2, observer.events.size)
    }
}
