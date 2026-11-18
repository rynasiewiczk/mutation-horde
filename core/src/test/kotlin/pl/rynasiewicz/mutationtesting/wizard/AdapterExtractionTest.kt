package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.controller.AdapterStamp
import pl.rynasiewicz.mutationtesting.controller.AdapterTreeHash
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

class AdapterExtractionTest {
    @TempDir
    lateinit var root: Path

    private val dart = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }

    private val bundle = mapOf(
        "bin/adapter.dart" to "void main() {}\n",
        "lib/src/run.dart" to "// run\n",
        "pubspec.yaml" to "name: dart_mutant_adapter\n",
        "test/adapter_test.dart" to "// not extracted\n",
    ).mapValues { it.value.toByteArray() }

    private val dir get() = root.resolve(".mutation/adapters/dart_mutant")

    private fun extract(contents: Map<String, ByteArray> = bundle) = AdapterExtraction.extract(root, dart, contents)

    private fun stamp() = (AdapterStamp.read(root, "dart_mutant") as AdapterStamp.Read.Found).stamp

    @Test
    fun `extracted files land under the adapter folder with a stamp`() {
        val result = extract()

        assertInstanceOf(ExtractionResult.Extracted::class.java, result)
        assertEquals(listOf("bin/adapter.dart", "lib/src/run.dart", "pubspec.yaml"), AdapterTreeHash.files(dir, dart.buildOutput))
        assertEquals("void main() {}\n", dir.resolve("bin/adapter.dart").readText())
        assertTrue(Files.isRegularFile(dir.resolve(AdapterStamp.FILE_NAME)))
        assertFalse(Files.exists(dir.resolve("test")))
    }

    @Test
    fun `the stamp hash covers every extracted file and records the bundled version`() {
        extract()

        assertEquals(AdapterTreeHash.of(dir, dart.buildOutput), stamp().hash)
        assertEquals(BundledAdapters.version(dart, bundle), stamp().version)
        assertFalse(AdapterStamp.modified(root, "dart_mutant"))
    }

    @Test
    fun `changing one byte in any extracted file changes the hash`() {
        extract()
        for (relative in AdapterTreeHash.files(dir, dart.buildOutput)) {
            val file = dir.resolve(relative)
            val original = file.readBytes()
            file.writeBytes(original.copyOf().also { it[0] = (it[0] + 1).toByte() })

            assertTrue(AdapterStamp.modified(root, "dart_mutant"), relative)
            file.writeBytes(original)
        }
        assertFalse(AdapterStamp.modified(root, "dart_mutant"))
    }

    @Test
    fun `file order and line endings do not change the hash`() {
        extract()
        val reversed = bundle.entries.reversed().associate { it.key to it.value }

        assertEquals(BundledAdapters.version(dart, bundle), BundledAdapters.version(dart, reversed))
        dir.resolve("lib/src/run.dart").writeText("// run\r\n")
        assertFalse(AdapterStamp.modified(root, "dart_mutant"))
    }

    @Test
    fun `re-extracting over an unmodified copy updates it`() {
        extract()
        val newer = bundle - "lib/src/run.dart" + ("bin/adapter.dart" to "void main() { run(); }\n".toByteArray()) +
            ("lib/src/next.dart" to "// next\n".toByteArray())

        val result = extract(newer)

        assertInstanceOf(ExtractionResult.Extracted::class.java, result)
        assertEquals(listOf("bin/adapter.dart", "lib/src/next.dart", "pubspec.yaml"), AdapterTreeHash.files(dir, dart.buildOutput))
        assertEquals("void main() { run(); }\n", dir.resolve("bin/adapter.dart").readText())
        assertEquals(BundledAdapters.version(dart, newer), stamp().version)
        assertFalse(AdapterStamp.modified(root, "dart_mutant"))
    }

    @Test
    fun `a modified copy gets a manual-merge result and nothing is overwritten`() {
        extract()
        val before = stamp()
        dir.resolve("bin/adapter.dart").writeText("// my fix\n")

        val result = extract(bundle + ("pubspec.yaml" to "name: newer\n".toByteArray()))

        assertInstanceOf(ExtractionResult.ManualMerge::class.java, result)
        assertEquals("// my fix\n", dir.resolve("bin/adapter.dart").readText())
        assertEquals("name: dart_mutant_adapter\n", dir.resolve("pubspec.yaml").readText())
        assertEquals(before, stamp())
    }

    @Test
    fun `a deleted file counts as modified`() {
        extract()
        Files.delete(dir.resolve("lib/src/run.dart"))

        assertTrue(AdapterStamp.modified(root, "dart_mutant"))
        assertInstanceOf(ExtractionResult.ManualMerge::class.java, extract())
        assertFalse(Files.exists(dir.resolve("lib/src/run.dart")))
    }

    @Test
    fun `a failure mid-extraction leaves the previous copy and stamp untouched`() {
        extract()
        val before = stamp()
        val newer = bundle + ("bin/adapter.dart" to "void main() { run(); }\n".toByteArray())
        var writes = 0
        val failing = { file: Path, bytes: ByteArray ->
            if (++writes > 1) throw java.io.IOException("disk full")
            Files.write(file, bytes)
            Unit
        }

        assertThrows(java.io.IOException::class.java) { AdapterExtraction.extract(root, dart, newer, emptyList(), failing) }

        assertEquals(before, stamp())
        assertEquals("void main() {}\n", dir.resolve("bin/adapter.dart").readText())
        assertFalse(AdapterStamp.modified(root, "dart_mutant"))
        assertEquals(listOf("dart_mutant"), Files.list(dir.parent).use { s -> s.map { it.fileName.toString() }.toList() })

        assertInstanceOf(ExtractionResult.Extracted::class.java, extract(newer))
        assertEquals("void main() { run(); }\n", dir.resolve("bin/adapter.dart").readText())
        assertEquals(listOf("dart_mutant"), Files.list(dir.parent).use { s -> s.map { it.fileName.toString() }.toList() })
    }

    @Test
    fun `a first extraction that fails leaves no adapter folder behind`() {
        val failing = { _: Path, _: ByteArray -> throw java.io.IOException("disk full") }

        assertThrows(java.io.IOException::class.java) { AdapterExtraction.extract(root, dart, bundle, emptyList(), failing) }

        assertFalse(Files.exists(dir))
        assertEquals(AdapterStamp.Read.Absent, AdapterStamp.read(root, "dart_mutant"))
        assertInstanceOf(ExtractionResult.Extracted::class.java, extract())
    }

    @Test
    fun `files present without a stamp are not overwritten`() {
        Files.createDirectories(dir.resolve("bin"))
        dir.resolve("bin/adapter.dart").writeText("// hand-copied\n")

        assertInstanceOf(ExtractionResult.ManualMerge::class.java, extract())
        assertEquals("// hand-copied\n", dir.resolve("bin/adapter.dart").readText())
        assertEquals(AdapterStamp.Read.Absent, AdapterStamp.read(root, "dart_mutant"))
    }

    @Test
    fun `a failed second move of the swap restores the previous copy and leaves no staging folder`() {
        extract()
        val before = stamp()
        val newer = bundle + ("bin/adapter.dart" to "void main() { run(); }\n".toByteArray())
        var moves = 0
        val failing = { from: Path, to: Path ->
            if (++moves == 2) throw java.nio.file.AccessDeniedException(from.toString())
            Files.move(from, to, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            Unit
        }

        assertThrows(java.nio.file.AccessDeniedException::class.java) {
            AdapterExtraction.extract(root, dart, newer, emptyList(), move = failing)
        }

        assertEquals(before, stamp())
        assertEquals("void main() {}\n", dir.resolve("bin/adapter.dart").readText())
        assertEquals(listOf("dart_mutant"), Files.list(dir.parent).use { s -> s.map { it.fileName.toString() }.toList() })
    }

    @Test
    fun `a failed first move of the swap leaves no staging folder`() {
        extract()
        val failing = { from: Path, _: Path -> throw java.nio.file.AccessDeniedException(from.toString()) }

        assertThrows(java.nio.file.AccessDeniedException::class.java) {
            AdapterExtraction.extract(root, dart, bundle + ("pubspec.yaml" to "x\n".toByteArray()), emptyList(), move = failing)
        }

        assertEquals("name: dart_mutant_adapter\n", dir.resolve("pubspec.yaml").readText())
        assertEquals(listOf("dart_mutant"), Files.list(dir.parent).use { s -> s.map { it.fileName.toString() }.toList() })
    }
}
