package pl.rynasiewicz.mutationtesting.wizard

import pl.rynasiewicz.mutationtesting.contract.ContractGate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Tag
import kotlin.io.path.invariantSeparatorsPathString
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Os
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText

class StrykerNetDescriptorTest {
    @TempDir
    lateinit var root: Path

    private val descriptor = AdapterDescriptors.bundled().single { it.id == "stryker-net" }

    private fun write(path: String, text: String = "") {
        val file = root.resolve(path)
        file.parent.createDirectories()
        file.writeText(text)
    }

    private fun proposals() = WorkspaceDetection.detect(root, listOf(descriptor), root).proposals

    private fun csproj(frameworks: String) = "<Project Sdk=\"Microsoft.NET.Sdk\"><PropertyGroup>$frameworks</PropertyGroup></Project>\n"

    @Test
    fun `it passes the descriptor schema`() {
        val loaded = AdapterDescriptors.parse(javaClass.getResource("${AdapterDescriptors.RESOURCE_ROOT}/stryker-net.json")!!.readText())
        assertTrue(loaded is DescriptorLoad.Ok, loaded.toString())
        assertEquals("stryker_net", (loaded as DescriptorLoad.Ok).descriptor.adapter)
    }

    @Test
    fun `the adapter folder shields its build from the host repo's msbuild files`() {
        val dir = Path.of("../adapters/stryker_net/src/StrykerNetAdapter")
        for (name in listOf("Directory.Build.props", "Directory.Build.targets", "Directory.Packages.props")) {
            val file = dir.resolve(name)
            assertTrue(Files.isRegularFile(file), "$name must exist so MSBuild stops searching upward at the adapter folder")
            assertTrue(file.toFile().readText().contains("<Project"), name)
        }
        for (name in listOf("Directory.Build.props", "Directory.Build.targets", "Directory.Packages.props")) {
            assertTrue(descriptor.extracts("src/StrykerNetAdapter/$name"), "$name must ship through the extract globs")
        }
    }

    @Test
    fun `the run command does not pass a baseline directory while the mode is disabled`() {
        write("Foo.sln")
        val run = DescriptorWorkspace.generate(descriptor, "foo", ".", DescriptorWorkspace.defaultAnswers(descriptor, root))["adapter"]["run"].map { it.asText() }
        assertFalse("--baseline-dir" in run, run.toString())
        assertFalse(run.any { it.contains("historyDir") }, run.toString())
    }

    @Test
    fun `a sln folder is proposed`() {
        write("Foo.sln")
        write("Foo.sln.bak")
        assertEquals(listOf("."), proposals().map { it.root })
    }

    @Test
    fun `a slnx folder is proposed`() {
        write("app/Foo.slnx")
        assertEquals(listOf("app"), proposals().map { it.root })
    }

    @Test
    fun `a mixed C# and F# solution is still proposed`() {
        write("Mixed.sln")
        write("Lib/Lib.csproj", csproj("<TargetFramework>net8.0</TargetFramework>"))
        write("Fs/Fs.fsproj", csproj("<TargetFramework>net8.0</TargetFramework>"))
        assertEquals(listOf("."), proposals().map { it.root })
    }

    @Test
    fun `loose csproj files with no solution form one workspace at their common folder`() {
        write("src/A/A.csproj")
        write("src/B/B.csproj")
        assertEquals(listOf("src"), proposals().map { it.root })
    }

    @Test
    fun `targetFramework is asked only with a multi-targeted project`() {
        write("Foo.sln")
        write("Lib/Lib.csproj", csproj("<TargetFramework>net8.0</TargetFramework>"))
        assertTrue(DescriptorWorkspace.askedQuestions(descriptor, root).none { it.id == "targetFramework" })
        assertEquals("", DescriptorWorkspace.defaultAnswers(descriptor, root)["targetFramework"])
    }

    @Test
    fun `targetFramework is prefilled from the first TargetFrameworks value`() {
        write("Foo.sln")
        write("Lib/Lib.csproj", csproj("<TargetFrameworks>net8.0;net48</TargetFrameworks>"))
        assertTrue(DescriptorWorkspace.askedQuestions(descriptor, root).any { it.id == "targetFramework" })
        assertEquals("net8.0", DescriptorWorkspace.defaultAnswers(descriptor, root)["targetFramework"])
    }

    @Test
    fun `the generated workspace passes an empty framework when none was asked`() {
        write("Foo.sln")
        val answers = DescriptorWorkspace.defaultAnswers(descriptor, root)
        val run = DescriptorWorkspace.generate(descriptor, "foo", ".", answers)["adapter"]["run"].map { it.asText() }
        val i = run.indexOf("--target-framework")
        assertEquals("", run[i + 1])
    }

    private fun probe(vararg outputs: Pair<String, VersionProbe.Output>): VersionProbe = VersionProbe { argv, _, _ ->
        outputs.toMap()[argv.joinToString(" ")] ?: VersionProbe.Output.NotStarted
    }

    private fun ok(stdout: String) = VersionProbe.Output.Exited(0, stdout, "")

    private val header = "Package Id      Version      Commands\n-------------------------------------\n"
    private val dotnet = "dotnet --version" to ok("10.0.102\n")

    private fun check(p: VersionProbe) = PrerequisiteCheck.check(descriptor, root, Os.LINUX, p).associateBy { it.prerequisite.id }

    @Test
    fun `missing dotnet is flagged with an install hint`() {
        val r = check(probe())
        assertEquals(PrerequisiteCheck.Status.MISSING, r.getValue("dotnet").status)
        assertTrue("dotnet.microsoft.com" in r.getValue("dotnet").hint, r.getValue("dotnet").hint)
    }

    @Test
    fun `missing dotnet-stryker in both tool lists is flagged with the install command`() {
        val r = check(probe(dotnet, "dotnet tool list --local" to ok(header), "dotnet tool list -g" to ok(header)))
        assertEquals(PrerequisiteCheck.Status.MISSING, r.getValue("strykerNet").status)
        assertTrue("dotnet tool install dotnet-stryker" in r.getValue("strykerNet").hint)
    }

    @Test
    fun `a local dotnet-stryker is found`() {
        val r = check(probe(dotnet, "dotnet tool list --local" to ok(header + "dotnet-stryker  5.0.0  dotnet-stryker  /x/dotnet-tools.json\n")))
        assertEquals(PrerequisiteCheck.Status.OK, r.getValue("strykerNet").status)
        assertEquals("5.0.0", r.getValue("strykerNet").found)
    }

    @Test
    fun `a global dotnet-stryker is found when no local one is`() {
        val r = check(probe(dotnet, "dotnet tool list --local" to ok(header), "dotnet tool list -g" to ok(header + "dotnet-stryker  5.1.2  dotnet-stryker\n")))
        assertEquals(PrerequisiteCheck.Status.OK, r.getValue("strykerNet").status)
        assertEquals("5.1.2", r.getValue("strykerNet").found)
    }

    @Test
    fun `a version below the floor is flagged with the update command`() {
        val r = check(probe(dotnet, "dotnet tool list --local" to ok(header + "dotnet-stryker  4.8.0  dotnet-stryker  x\n")))
        assertEquals(PrerequisiteCheck.Status.TOO_OLD, r.getValue("strykerNet").status)
        assertTrue("dotnet tool update dotnet-stryker" in r.getValue("strykerNet").hint)
    }

    @Test
    fun `tool lists run in the workspace root, where the local manifest is found`() {
        val dirs = mutableListOf<Path?>()
        PrerequisiteCheck.check(descriptor, root, Os.LINUX, VersionProbe { _, _, dir -> dirs += dir; VersionProbe.Output.NotStarted })
        assertTrue(dirs.all { it == root }, dirs.toString())
    }

    @Test
    fun `only the adapter sources are bundled and extracted, never build output or its tests`() {
        val files = BundledAdapters.bundle("stryker_net").files.filter(descriptor::extracts)
        assertTrue("src/StrykerNetAdapter/StrykerNetAdapter.csproj" in files, files.toString())
        assertTrue(files.none { "/bin/" in "/$it" || "/obj/" in "/$it" || it.startsWith("tests/") }, files.toString())
    }

    @Test
    @Tag("adapter")
    fun `prepare builds a fresh extract into a runnable adapter`() {
        ContractGate.assumeSelected("stryker-net")
        assumeTrue(dotnetInstalled(), "dotnet is not installed")
        assertTrue(AdapterExtraction.extract(root, descriptor) is ExtractionResult.Extracted)
        val generated = DescriptorWorkspace.generate(descriptor, "w", ".", DescriptorWorkspace.defaultAnswers(descriptor, root))
        fun argv(key: String) = generated["adapter"][key].map { it.asText().replace("\${workspaceRoot}", root.toString()) }
        fun tree() = Files.walk(root).use { paths -> paths.map { root.relativize(it).invariantSeparatorsPathString }.toList().toSet() }
        val before = tree()
        assertEquals(0, exec(argv("prepare")).first)
        // The build writes into the adapter project's bin/ and obj/ and nowhere else under the workspace.
        val project = ".mutation/adapters/stryker_net/src/StrykerNetAdapter"
        val added = tree() - before
        assertTrue(added.isNotEmpty() && added.all { it.startsWith("$project/bin") || it.startsWith("$project/obj") }, added.toString())
        assertTrue(Files.isDirectory(root.resolve("$project/bin")) && Files.isDirectory(root.resolve("$project/obj")))
        val (code, out) = exec(argv("describe").takeWhile { it != "describe" } + "nonsense")
        assertEquals(2, code)
        assertTrue("unknown command" in out, out)
        assertFalse(Files.exists(root.resolve(".mutation/adapters/stryker_net/tests")))
    }

    @Test
    fun `listImports runs the adapter dll on the workspace, shares the dll with describe and has no windows variant`() {
        val adapter = descriptor.workspace["adapter"]
        val argv = adapter["listImports"].map { it.asText() }
        assertEquals(
            listOf("dotnet", adapter["describe"][1].asText(), "listImports", "--workspace", "\${workspaceRoot}"),
            argv,
        )
        assertTrue(adapter["windows"] == null || adapter["windows"]["listImports"] == null, "dotnet and the dll path work the same on Windows")
    }

    @Test
    fun `the listImports argv passes the argv rules`() {
        val argv = descriptor.workspace["adapter"]["listImports"].map { it.asText() }
        assertEquals(null, pl.rynasiewicz.mutationtesting.config.ArgvRules.problem(pl.rynasiewicz.mutationtesting.config.Adapter(), argv))
    }

    private fun dotnetInstalled() = runCatching { exec(listOf("dotnet", "--version")).first == 0 }.getOrDefault(false)

    private fun exec(argv: List<String>): Pair<Int, String> {
        val process = ProcessBuilder(argv).directory(root.toFile()).redirectErrorStream(true).start()
        process.outputStream.close()
        val out = process.inputStream.bufferedReader().readText()
        check(process.waitFor(5, TimeUnit.MINUTES))
        return process.exitValue() to out
    }

    @org.junit.jupiter.api.Test
    fun `Stryker NET is declared as 5_x`() {
        val p = descriptor.prerequisites.filterIsInstance<Prerequisite.Tool>().single { it.id == "strykerNet" }
        assertEquals(SupportedRange("5.0.0", "6.0.0", "5.x"), p.supported)
        assertEquals("5.0.0", p.minVersion)
    }
}
