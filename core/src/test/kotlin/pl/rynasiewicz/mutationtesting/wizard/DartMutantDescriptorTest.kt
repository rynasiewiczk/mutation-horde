package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.FileSystems
import java.nio.file.Path

class DartMutantDescriptorTest {
    private val descriptor = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }

    private fun tool(id: String) = descriptor.prerequisites.filterIsInstance<Prerequisite.Tool>().single { it.id == id }

    @Test
    fun `it passes the descriptor schema`() {
        val loaded = AdapterDescriptors.parse(javaClass.getResource("${AdapterDescriptors.RESOURCE_ROOT}/dart_mutant.json")!!.readText())
        assertTrue(loaded is DescriptorLoad.Ok, loaded.toString())
    }

    @Test
    fun `it declares protocol version 2`() {
        assertEquals(2, descriptor.protocolVersion)
    }

    @Test
    fun `it extracts the bundled dart_mutant adapter`() {
        assertEquals("dart_mutant", descriptor.adapter)
        assertEquals(listOf("pubspec.yaml"), descriptor.markers)
        val bundled = BundledAdapters.bundle("dart_mutant").files
        val matched = bundled.filter { file -> descriptor.extractInclude.any { glob(it).matches(Path.of(file)) } }
        assertTrue("bin/adapter.dart" in matched && "bin/describe.dart" in matched && "pubspec.yaml" in matched, matched.toString())
    }

    @Test
    fun `dart_mutant and flutter are tool prerequisites with an install hint`() {
        assertEquals(listOf("dart_mutant", "--version"), tool("dartMutant").command)
        assertTrue("0.5.1" in tool("dartMutant").hint, tool("dartMutant").hint)
        assertEquals(listOf("flutter", "--version"), tool("flutter").command)
        assertEquals("flutter.bat", tool("flutter").windowsExecutable)
    }

    @Test
    fun `it declares no sample capability and keeps the rest`() {
        val caps = descriptor.workspace["adapter"]["capabilities"].map { it.asText() }
        assertTrue("sample" !in caps, caps.toString())
        assertTrue("parallelJobs" in caps)
    }

    @Test
    fun `it installs exactly 0 5 1 from the GitHub release with each asset's SHA-256, with no bat dependency`() {
        val dm = tool("dartMutant")
        assertEquals("https://github.com/Nimblesite/dart_mutant/releases/tag/v0.5.1", dm.install!!.docs)
        assertEquals(emptyList<String>(), dm.install!!.command)
        assertEquals(null, dm.windowsExecutable)
        listOf(
            "3337e0fd33b6081419fe60ee61673182795e49e5b1d249a66a38c350387cedb2",
            "a7426df93ded5d898a7e748f85277242dd1428bde26f8b0e7d12483878ca6435",
            "d6d9e0c5aca17e84b9d14455b22dd6d47a4e2effe7d86a770775aa3ea1140794",
        ).forEach { assertTrue(it in dm.hint, it) }
        assertTrue("pub global activate" !in dm.install.toString() && "unrelated 0.2" in dm.hint, "the pub package is a different tool")
    }

    @Test
    fun `dart pub get in the extracted adapter is a prerequisite`() {
        val pubGet = descriptor.prerequisites.filterIsInstance<Prerequisite.File>().single()
        assertEquals("\${adapterDir}/.dart_tool/package_config.json", pubGet.path)
        assertTrue("dart pub get" in pubGet.hint && "\${adapterDir}" in pubGet.hint, pubGet.hint)
    }

    @Test
    fun `the package question defaults from pubspec name and feeds --package`() {
        val question = descriptor.questions.single { it.id == "package" }
        assertEquals("pubspec.yaml", question.defaultFrom?.file)
        val run = descriptor.workspace["adapter"]["run"].map { it.asText() }
        assertEquals("\${answer:package}", run[run.indexOf("--package") + 1])
    }

    @Test
    fun `the generated config lists targets through the adapter's list_targets script`() {
        val generated = DescriptorWorkspace.generate(descriptor, "main", ".", mapOf("package" to "photomatch_fieldtest"))
        val argv = generated["adapter"]["listTargets"].map { it.asText() }
        assertTrue(argv.any { it.endsWith("bin/list_targets.dart") }, argv.toString())
        assertEquals("\${workspaceRoot}", argv[argv.indexOf("--workspace") + 1])
        assertEquals("photomatch_fieldtest", argv[argv.indexOf("--package") + 1])
    }

    @Test
    fun `the generated config prints the import graph through the adapter's list_imports script`() {
        val generated = DescriptorWorkspace.generate(descriptor, "main", ".", mapOf("package" to "photomatch_fieldtest"))
        val argv = generated["adapter"]["listImports"].map { it.asText() }
        assertTrue(argv.any { it.endsWith("bin/list_imports.dart") }, argv.toString())
        assertEquals("\${workspaceRoot}", argv[argv.indexOf("--workspace") + 1])
        assertEquals("photomatch_fieldtest", argv[argv.indexOf("--package") + 1])
    }

    @Test
    fun `it does not mutate in place`() {
        assertEquals(false, descriptor.workspace["adapter"]["mutatesInPlace"].asBoolean())
    }

    @Test
    fun `its single-mutant run edits files in place although a whole run does not`() {
        assertEquals(true, descriptor.workspace["adapter"]["mutantRunMutatesInPlace"].asBoolean())
    }

    @Test
    fun `it declares baselineRuns`() {
        assertTrue(descriptor.workspace["adapter"]["capabilities"].any { it.asText() == "baselineRuns" })
    }

    @Test
    fun `it declares ignores next to audit`() {
        val capabilities = descriptor.workspace["adapter"]["capabilities"].map { it.asText() }
        assertTrue("ignores" in capabilities && "audit" in capabilities, capabilities.toString())
    }

    @Test
    fun `it declares mutantTarget next to fileTarget`() {
        val capabilities = descriptor.workspace["adapter"]["capabilities"].map { it.asText() }
        assertTrue("mutantTarget" in capabilities && "fileTarget" in capabilities, capabilities.toString())
    }

    private fun glob(pattern: String) = FileSystems.getDefault().getPathMatcher("glob:$pattern")

    @Test
    fun `the generated tests pair files the same way as mobile_app's hand-written config`() {
        org.junit.jupiter.api.Assumptions.assumeTrue(Path.of("../../../.mutation-controller.json").toFile().exists(), "mobile/app's own config is not part of this repository")
        val handWritten = pl.rynasiewicz.mutationtesting.config.ConfigJson.read(Path.of("../../../.mutation-controller.json").toFile().readText())
        val generated = DescriptorWorkspace.generate(descriptor, "main", ".", mapOf("package" to "photomatch_fieldtest"))
        fun tests(node: com.fasterxml.jackson.databind.JsonNode) =
            pl.rynasiewicz.mutationtesting.config.ConfigJson.mapper.treeToValue(node, pl.rynasiewicz.mutationtesting.config.TestFiles::class.java)
        val expected = tests(handWritten["workspaces"][0]["tests"])
        val actual = tests(generated["tests"])
        assertEquals(expected.include, actual.include)
        assertEquals(expected.manifests, actual.manifests)
        assertEquals(pl.rynasiewicz.mutationtesting.config.NamingPresets.naming(expected), pl.rynasiewicz.mutationtesting.config.NamingPresets.naming(actual))
    }

    @Test
    fun `verification runs dart pub get in the extracted adapter, dart_bat on Windows`() {
        val root = Path.of("proj").toAbsolutePath()
        val adapterDir = root.resolve(DescriptorWorkspace.adapterDir("dart_mutant")).toString()

        assertEquals(listOf(listOf("dart", "pub", "get", "--directory", adapterDir)), descriptor.verifySetup(root, pl.rynasiewicz.mutationtesting.config.Os.LINUX))
        assertEquals("dart.bat", descriptor.verifySetup(root, pl.rynasiewicz.mutationtesting.config.Os.WINDOWS).single().first())
    }

    @Test
    fun `adapterPubGet is installed by the wizard and satisfied by setup`() {
        val pubGet = descriptor.prerequisites.single { it.id == "adapterPubGet" }
        assertEquals(RunBy.WIZARD, pubGet.install?.runBy)
        assertEquals(SatisfiedBy.SETUP, pubGet.satisfiedBy)
    }

    @Test
    fun `the adapterPubGet install argv equals the first verifySetup command`() {
        val root = Path.of("proj").toAbsolutePath()
        val pubGet = descriptor.prerequisites.single { it.id == "adapterPubGet" }
        for (os in listOf(pl.rynasiewicz.mutationtesting.config.Os.WINDOWS, pl.rynasiewicz.mutationtesting.config.Os.LINUX)) {
            assertEquals(descriptor.verifySetup(root, os)[0], descriptor.installCommand(pubGet, root, os), os.toString())
        }
    }

    @org.junit.jupiter.api.Test
    fun `dart_mutant is pinned to exactly 0_5_1 in the hint and the supported range`() {
        val p = descriptor.prerequisites.filterIsInstance<Prerequisite.Tool>().single { it.id == "dartMutant" }
        assertEquals(SupportedRange("0.5.1", "0.5.2", "0.5.1"), p.supported)
        assertTrue("dart_mutant 0.5.1" in p.hint, p.hint)
    }
}
