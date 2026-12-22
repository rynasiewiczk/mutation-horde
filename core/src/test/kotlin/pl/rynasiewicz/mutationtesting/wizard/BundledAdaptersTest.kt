package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.controller.AdapterTreeHash
import java.nio.file.Files
import java.nio.file.Path

class BundledAdaptersTest {
    private val excluded = Regex("""(^|/)(build|target|\.dart_tool|\.gradle)/|^test/|(^|/)src/test/""")

    @Test
    fun `every reference adapter is bundled`() {
        assertEquals(listOf("dart_mutant", "pit", "stryker_net", "strykerjs"), BundledAdapters.names())
    }

    @Test
    fun `the bundle leaves out build output and tests`() {
        for (name in BundledAdapters.names()) {
            val files = BundledAdapters.bundle(name).files
            assertTrue(files.isNotEmpty(), name)
            assertEquals(emptyList<String>(), files.filter { excluded.containsMatchIn(it) }, name)
        }
    }

    @Test
    fun `the bundle holds the adapter's entry points`() {
        val dart = BundledAdapters.bundle("dart_mutant").files
        assertTrue("bin/adapter.dart" in dart && "bin/describe.dart" in dart && "pubspec.yaml" in dart, dart.toString())
        val pit = BundledAdapters.bundle("pit").files
        assertTrue("listener/build.gradle.kts" in pit && pit.any { it.startsWith("listener/src/main/java/") }, pit.toString())
    }

    @Test
    fun `the bundle matches the source tree apart from what is excluded`() {
        val sources = Path.of("../adapters")
        for (name in BundledAdapters.names()) {
            // Unquoted, so non-ASCII paths (the Stryker.NET fixture's `Odd Dir Żółw`) compare as the bundle lists them.
            val tracked = ProcessBuilder("git", "-c", "core.quotePath=false", "ls-files", ".").directory(sources.resolve(name).toFile()).start()
                .inputStream.bufferedReader().readLines()
                .filterNot { excluded.containsMatchIn(it) }
                .sorted()
            // The PIT listener jar and its Maven repository are built by `bundleAdapters` and are not tracked.
            val bundled = BundledAdapters.bundle(name).files
            assertEquals(tracked, bundled.filterNot { it.startsWith("lib/pit-listener-") || it.startsWith("m2/") }, name)
            if (name == "pit") {
                assertEquals(1, bundled.count { Regex("""lib/pit-listener-[0-9.]+\.jar""").matches(it) }, bundled.toString())
                val m2 = bundled.filter { it.startsWith("m2/") }
                assertEquals(2, m2.size, "m2/ holds only the current listener: its jar and pom: $m2")
                assertTrue(m2.all { it.startsWith("m2/pl/rynasiewicz/mutationtesting/pit-listener/") }, m2.toString())
            }
        }
    }

    @Test
    fun `a descriptor's version is the tree hash of exactly the files it extracts`(@TempDir dir: Path) {
        for (descriptor in AdapterDescriptors.bundled()) {
            val copy = dir.resolve(descriptor.id)
            for ((file, bytes) in BundledAdapters.contents(descriptor.adapter).filterKeys(descriptor::extracts)) {
                val target = copy.resolve(file)
                Files.createDirectories(target.parent)
                Files.write(target, bytes)
            }
            assertEquals(AdapterTreeHash.of(copy, descriptor.buildOutput), BundledAdapters.version(descriptor), descriptor.id)
        }
    }

    @Test
    fun `a bundled file the descriptor does not extract leaves its version unchanged`() {
        val pit = AdapterDescriptors.bundled().first { it.id == "pit-gradle" }
        val contents = BundledAdapters.contents("pit")
        val base = BundledAdapters.version(pit, contents)
        val presetEdited = contents + ("presets/gradle/build.gradle.kts" to "changed".toByteArray())
        assertEquals(base, BundledAdapters.version(pit, presetEdited))
        val sourceEdited = contents + ("listener/build.gradle.kts" to "changed".toByteArray())
        assertEquals(base, BundledAdapters.version(pit, sourceEdited), "the listener source is not extracted: the jar is")
        val jar = contents.keys.single { it.startsWith("lib/pit-listener-") }
        assertNotEquals(base, BundledAdapters.version(pit, contents + (jar to "changed".toByteArray())))
        val repository = contents.keys.single { it.startsWith("m2/") && it.endsWith(".jar") }
        assertNotEquals(base, BundledAdapters.version(pit, contents + (repository to "changed".toByteArray())))
    }

    @Test
    fun `descriptors extracting the same files share a version`() {
        val byId = AdapterDescriptors.bundled().associateBy { it.id }
        assertEquals(BundledAdapters.version(byId.getValue("pit-gradle")), BundledAdapters.version(byId.getValue("pit-maven")))
    }

    @Test
    fun `bundle json lists the wrapper scripts as executable`() {
        val pit = BundledAdapters.bundle("pit")
        assertTrue(pit.executables.containsAll(listOf("listener/gradlew", "presets/gradle/gradlew")), pit.executables.toString())
        assertTrue(pit.executables.none { it.endsWith(".bat") || it.endsWith(".cmd") }, pit.executables.toString())
        assertTrue(pit.files.containsAll(pit.executables))
    }

    @Test
    fun `extraction marks the listed files executable on POSIX and is a no-op elsewhere`(@TempDir dir: Path) {
        Files.writeString(dir.resolve("gradlew"), "#!/bin/sh\n")
        Files.writeString(dir.resolve("gradlew.bat"), "@echo off\n")
        val posix = Files.getFileAttributeView(dir.resolve("gradlew"), java.nio.file.attribute.PosixFileAttributeView::class.java) != null
        assertEquals(posix, ExecutableBits.apply(dir, listOf("gradlew")))
        org.junit.jupiter.api.Assumptions.assumeTrue(posix, "POSIX file permissions are not supported here")
        val owner = java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE
        assertTrue(owner in Files.getPosixFilePermissions(dir.resolve("gradlew")))
        assertTrue(owner !in Files.getPosixFilePermissions(dir.resolve("gradlew.bat")))
    }

    @Test
    fun `every bundled descriptor validates`() {
        val ids = AdapterDescriptors.bundled().map { it.id }
        assertEquals(listOf("dart_mutant", "pit-gradle", "pit-maven", "stryker-net", "strykerjs-js", "strykerjs-ts"), ids)
    }

    @Test
    fun `only adapterPubGet is run by the wizard`() {
        val wizardRun = AdapterDescriptors.bundled().flatMap { d -> d.prerequisites.filter { it.install?.runBy == RunBy.WIZARD }.map { "${d.id}/${it.id}" } }
        assertEquals(listOf("dart_mutant/adapterPubGet"), wizardRun)
    }

    @Test
    fun `every tool prerequisite has an https docs link`() {
        for (d in AdapterDescriptors.bundled()) {
            for (tool in d.prerequisites.filterIsInstance<Prerequisite.Tool>()) {
                assertTrue(tool.install?.docs?.startsWith("https://") == true, "${d.id}/${tool.id}")
                assertEquals(RunBy.USER, tool.install?.runBy, "${d.id}/${tool.id}")
            }
        }
    }
}
