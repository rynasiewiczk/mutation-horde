package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.node.ObjectNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.readText
import kotlin.io.path.writeText

class RegenerateDiffTest {
    @TempDir
    lateinit var root: Path

    private val dart = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }

    private val bundle = mapOf(
        "bin/adapter.dart" to "void main() {}\n",
        "pubspec.yaml" to "name: dart_mutant_adapter\n",
    ).mapValues { it.value.toByteArray() }

    private fun config(name: String = "app", wsRoot: String = ".", version: Int = 1): GeneratedConfig {
        fun doc(withRoot: Boolean): ObjectNode = ConfigJson.mapper.createObjectNode().put("configVersion", version).put("protocolVersion", 1).also {
            val ws = it.putArray("workspaces").addObject().put("name", name)
            if (withRoot) ws.put("root", wsRoot).putObject("adapter").putArray("run").add("dart")
        }
        return GeneratedConfig(doc(true), doc(false))
    }

    private val adapters get() = listOf(AdapterTarget(root, dart, bundle))

    private fun write(config: GeneratedConfig) {
        RegenerateDiff.render(config.committed).let { root.resolve(ConfigFiles.COMMITTED).writeText(it) }
        RegenerateDiff.render(config.local).let { root.resolve(ConfigFiles.LOCAL).writeText(it) }
        AdapterExtraction.extract(root, dart, bundle, emptyList())
    }

    private fun preview(config: GeneratedConfig = config()) =
        assertInstanceOf(RegenerateDiff.Result.Preview::class.java, RegenerateDiff.plan(root, config, adapters))

    @Test
    fun `an unchanged project gives an empty diff`() {
        write(config())

        val p = preview()

        assertEquals(emptyList<FileChange>(), p.changes)
        assertEquals(emptyList<String>(), p.warnings)
    }

    @Test
    fun `a first run lists config and adapter files as new`() {
        val paths = preview().changes.map { root.relativize(it.path).invariantSeparatorsPathString }.toSet()

        assertEquals(
            setOf(ConfigFiles.COMMITTED, ConfigFiles.LOCAL, ".mutation/adapters/dart_mutant/bin/adapter.dart", ".mutation/adapters/dart_mutant/pubspec.yaml"),
            paths,
        )
    }

    @Test
    fun `a renamed workspace is warned about`() {
        write(config(name = "app"))

        val p = preview(config(name = "mobile"))

        assertTrue(p.warnings.any { "app" in it && "mobile" in it && "renamed" in it }, p.warnings.toString())
    }

    @Test
    fun `a changed root is warned about`() {
        write(config(wsRoot = "."))

        val p = preview(config(wsRoot = "sub"))

        assertTrue(p.warnings.any { "app" in it && "sub" in it && "root" in it }, p.warnings.toString())
    }

    @Test
    fun `a removed workspace is warned about`() {
        write(config(name = "app", wsRoot = "."))

        val p = preview(config(name = "other", wsRoot = "sub"))

        assertTrue(p.warnings.any { "'app'" in it && "removed" in it }, p.warnings.toString())
    }

    @Test
    fun `a newer configVersion is refused`() {
        root.resolve(ConfigFiles.COMMITTED).writeText("""{"configVersion": 99}""")

        val r = assertInstanceOf(RegenerateDiff.Result.Refused::class.java, RegenerateDiff.plan(root, config(), adapters))

        assertTrue("99" in r.message)
    }

    @Test
    fun `a malformed existing config is refused and left untouched`() {
        root.resolve(ConfigFiles.LOCAL).writeText("{nope")

        assertInstanceOf(RegenerateDiff.Result.Refused::class.java, RegenerateDiff.plan(root, config(), adapters))
        assertEquals("{nope", root.resolve(ConfigFiles.LOCAL).readText())
    }

    @Test
    fun `a changed bundled adapter file is in the diff`() {
        write(config())
        val newer = bundle + ("bin/adapter.dart" to "void main() { print(1); }\n".toByteArray())

        val p = assertInstanceOf(RegenerateDiff.Result.Preview::class.java, RegenerateDiff.plan(root, config(), listOf(AdapterTarget(root, dart, newer))))

        val change = p.changes.single()
        assertTrue(change.path.endsWith("bin/adapter.dart"))
        assertEquals("void main() {}\n", change.before)
    }

    @Test
    fun `a binary adapter file is listed by size, not decoded`() {
        write(config())
        val jar = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0xFF.toByte(), 0xFE.toByte(), 0x00, 0xC3.toByte())
        val newer = bundle + ("bin/wrapper.jar" to jar)
        val d = dart.copy(extractInclude = dart.extractInclude + "bin/*.jar")

        val p = assertInstanceOf(RegenerateDiff.Result.Preview::class.java, RegenerateDiff.plan(root, config(), listOf(AdapterTarget(root, d, newer))))

        val change = p.changes.single()
        assertTrue(change.binary)
        assertEquals(null, change.before)
        assertEquals("binary, 8 bytes", change.after)
    }

    @Test
    fun `a modified extracted adapter becomes a manual merge with no overwrite`() {
        write(config())
        val edited = root.resolve(".mutation/adapters/dart_mutant/pubspec.yaml")
        edited.writeText("name: mine\n")
        val newer = bundle + ("pubspec.yaml" to "name: newer\n".toByteArray())

        val p = assertInstanceOf(RegenerateDiff.Result.Preview::class.java, RegenerateDiff.plan(root, config(), listOf(AdapterTarget(root, dart, newer))))

        assertEquals(listOf("dart_mutant"), p.manualMerges.map { it.adapter })
        assertTrue(p.changes.none { it.path.startsWith(root.resolve(".mutation")) })
        assertEquals("name: mine\n", edited.readText())
    }

    @Test
    fun `a CRLF copy of the bundled adapter files gives an empty adapter diff`() {
        write(config())
        val dir = root.resolve(".mutation/adapters/dart_mutant")
        for (f in listOf("bin/adapter.dart", "pubspec.yaml")) dir.resolve(f).writeText(dir.resolve(f).readText().replace("\n", "\r\n"))

        val p = preview()

        assertEquals(emptyList<FileChange>(), p.changes)
        assertEquals(emptyList<ManualMerge>(), p.manualMerges)
    }

    @Test
    fun `a manual-merge note names the bundled file and the local file to compare`() {
        write(config())
        root.resolve(".mutation/adapters/dart_mutant/pubspec.yaml").writeText("name: mine\n")
        val newer = bundle + ("pubspec.yaml" to "name: newer\n".toByteArray())

        val p = assertInstanceOf(RegenerateDiff.Result.Preview::class.java, RegenerateDiff.plan(root, config(), listOf(AdapterTarget(root, dart, newer))))

        val note = p.manualMerges.single().note()
        assertTrue("${BundledAdapters.ROOT}/dart_mutant/pubspec.yaml" in note, note)
        assertTrue(root.resolve(".mutation/adapters/dart_mutant/pubspec.yaml").toString() in note, note)
        assertTrue("bin/adapter.dart" !in note, note)
    }

    @Test
    fun `warnings and manual-merge notes contain no template placeholders`() {
        write(config(name = "app"))
        root.resolve(".mutation/adapters/dart_mutant/pubspec.yaml").writeText("name: mine\n")

        val p = preview(config(name = "mobile", wsRoot = "sub"))

        val texts = p.warnings + p.manualMerges.map { it.note() }
        assertTrue(texts.isNotEmpty())
        assertTrue(texts.none { "\${" in it }, texts.toString())
    }

    @Test
    fun `the spinner shows only while prerequisites are probing`() {
        assertTrue(PrerequisiteProbe.PROBING.spinnerVisible)
        assertTrue(!PrerequisiteProbe.DONE.spinnerVisible)
        assertTrue(!PrerequisiteProbe.FAILED.spinnerVisible)
    }
}
