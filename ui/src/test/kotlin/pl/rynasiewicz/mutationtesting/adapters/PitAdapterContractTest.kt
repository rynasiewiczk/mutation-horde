package pl.rynasiewicz.mutationtesting.adapters

import pl.rynasiewicz.mutationtesting.contract.ContractGate
import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.ConfigJson
import pl.rynasiewicz.mutationtesting.protocol.ContractSuite
import pl.rynasiewicz.mutationtesting.config.ConfigFiles
import pl.rynasiewicz.mutationtesting.wizard.AdapterDescriptors
import pl.rynasiewicz.mutationtesting.wizard.AdapterExtraction
import pl.rynasiewicz.mutationtesting.wizard.BundledAdapters
import pl.rynasiewicz.mutationtesting.wizard.ExtractionResult
import pl.rynasiewicz.mutationtesting.wizard.PrerequisiteCheck
import pl.rynasiewicz.mutationtesting.wizard.WizardFixtures
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/** The contract tests run real PIT; they are slow, so they run as `./gradlew adapterContractTest`, not in `test`. */
class PitAdapterContractTest {
    @TempDir
    lateinit var scratch: Path

    private val pit: Path = Path.of("../adapters/pit").toAbsolutePath().normalize()

    private fun copyTree(from: Path, to: Path, keep: (String) -> Boolean) {
        Files.walk(from).use { paths ->
            paths.forEach { source ->
                val relative = from.relativize(source)
                if (relative.toString().isEmpty() || !relative.all { keep(it.toString()) }) return@forEach
                val target = to.resolve(relative.toString())
                if (Files.isDirectory(source)) Files.createDirectories(target)
                else Files.copy(source, target.also { Files.createDirectories(it.parent) })
            }
        }
    }

    private fun report(): JsonNode = ConfigJson.read(Files.readString(scratch.resolve("report.json")))

    private fun mutants(report: JsonNode) = report["files"].properties().flatMap { it.value["mutants"].toList() }

    @Test
    @Tag("adapter")
    fun `the Gradle fixture passes the contract suite on the plugin's own Kotlin code`() {
        ContractGate.assumeSelected("pit")
        // One small file keeps the two runs the suite makes to check stableIds short.
        val driver = ConfigDriver(Path.of("").toAbsolutePath(), "src/main/kotlin/pl/rynasiewicz/mutationtesting/config/NamingPattern.kt", scratch, workspaceName = "core")
        val result = ContractSuite().check(driver)
        assertTrue(result.passed) { "${result.findings}\n${driver.output.joinToString("\n")}" }
        val mutants = mutants(report())
        assertTrue(mutants.isNotEmpty())
        assertTrue(mutants.none { "kotlin/jvm/internal/Intrinsics" in it["description"].asText() })
        assertTrue(driver.output.any { "PIT mutation score: " in it }, driver.output.toString())
    }

    @Test
    @Tag("adapter")
    fun `the Maven validation fixture passes the contract suite on its Java sample with an empty local repository`() {
        ContractGate.assumeSelected("pit")
        // Under build/, emptied first and left behind: Maven's repository can stay locked a moment on Windows.
        val root = Path.of("build/pit-maven-route-scratch").toAbsolutePath()
        root.toFile().deleteRecursively()
        val project = root.resolve("jvm with spaces")
        copyTree(Path.of("../validation/jvm").toAbsolutePath().normalize(), project) { it != "target" && it != ".mutation" }
        // What the wizard's extraction puts under .mutation/adapters/pit, taken from the bundle the plugin ships.
        val bundled = BundledAdapters.contents("pit").filterKeys { it == "listener.init.gradle" || it.startsWith("lib/") || it.startsWith("m2/") }
        assertTrue(bundled.keys.any { it.startsWith("m2/") && it.endsWith(".pom") }, bundled.keys.toString())
        for ((name, bytes) in bundled) {
            val target = project.resolve(".mutation/adapters/pit/$name")
            Files.createDirectories(target.parent)
            Files.write(target, bytes)
        }
        // The user's local repository, empty: nothing of the listener may reach it, and the build must not need it there.
        val localRepo = root.resolve("local-repo")
        Files.createDirectories(project.resolve(".mvn"))
        Files.writeString(project.resolve(".mvn/maven.config"), "-Dmaven.repo.local=${localRepo.invariantSeparatorsPathString}\n")
        val driver = ConfigDriver(project, "", scratch, mapOf("tests" to ""))
        val result = ContractSuite().check(driver)
        assertTrue(result.passed, result.findings.toString())
        val statuses = mutants(report()).map { it["status"].asText() }.toSet()
        assertEquals(setOf("Killed", "Survived", "NoCoverage", "Timeout"), statuses)
        assertTrue(driver.output.any { "PIT mutation score: " in it }, driver.output.toString())
        assertTrue(Files.isDirectory(localRepo.resolve("org/pitest")), "the run used the empty repository")
        assertTrue(!Files.exists(localRepo.resolve("pl/rynasiewicz")), "the listener is read from the tail, never copied into the user's repository")
    }

    @Test
    @Tag("adapter")
    fun `Maven 3_8 is refused by the wizard check and cannot reach the bundled listener for real`() {
        ContractGate.assumeSelected("pit")
        val root = Path.of("build/pit-maven-38-scratch").toAbsolutePath()
        root.toFile().deleteRecursively()
        val project = root.resolve("jvm 3.8")
        copyTree(Path.of("../validation/jvm").toAbsolutePath().normalize(), project) { it != "target" && it != ".mutation" }
        for ((name, bytes) in BundledAdapters.contents("pit").filterKeys { it == "listener.init.gradle" || it.startsWith("lib/") || it.startsWith("m2/") }) {
            val target = project.resolve(".mutation/adapters/pit/$name")
            Files.createDirectories(target.parent)
            Files.write(target, bytes)
        }
        val properties = project.resolve(".mvn/wrapper/maven-wrapper.properties")
        Files.writeString(properties, Files.readString(properties).replace(Regex("apache-maven/[0-9.]+/apache-maven-[0-9.]+-bin"), "apache-maven/3.8.8/apache-maven-3.8.8-bin"))
        val localRepo = root.resolve("local-repo")
        Files.writeString(project.resolve(".mvn/maven.config"), "-Dmaven.repo.local=${localRepo.invariantSeparatorsPathString}\n")

        val wrapper = PrerequisiteCheck.check(AdapterDescriptors.bundled().single { it.id == "pit-maven" }, project)
            .single { it.prerequisite.id == "mavenWrapper" }
        assertEquals(PrerequisiteCheck.Status.TOO_OLD, wrapper.status, wrapper.toString())

        // Maven 3.8 ignores maven.repo.local.tail, so the listener the plugin ships is not found: why the wizard refuses.
        val driver = ConfigDriver(project, "", scratch, mapOf("tests" to ""))
        val failed = runCatching { driver.describe() }
        assertTrue(failed.isFailure, "describe on Maven 3.8 succeeded: ${failed.getOrNull()}")
        assertTrue(Files.isDirectory(localRepo.resolve("org/apache/maven")) || Files.isDirectory(localRepo.resolve("org/codehaus")), "Maven 3.8 ran against the empty repository")
        // Maven 3.8 leaves *.lastUpdated markers of the failed lookup; no listener jar may arrive.
        val listenerJars = localRepo.resolve("pl/rynasiewicz").toFile().walkTopDown().filter { it.name.endsWith(".jar") }.toList()
        assertEquals(emptyList<java.io.File>(), listenerJars, "the listener never reaches the user's repository")
        // Failed for the right reason: Maven looked the listener up and did not find it (not a download or build error).
        val missed = localRepo.resolve("pl/rynasiewicz/mutationtesting/pit-listener").toFile().walkTopDown().filter { it.name.endsWith(".lastUpdated") }.toList()
        assertTrue(missed.isNotEmpty(), "describe failed, but not on the missing pit-listener: no lookup marker under $localRepo")
    }

    @Test
    @Tag("adapter")
    fun `a fresh clone configured by the wizard reaches describe and a run with an empty local repository and no prepare step`() {
        ContractGate.assumeSelected("pit")
        val root = Path.of("build/pit-fresh-clone-scratch").toAbsolutePath()
        root.toFile().deleteRecursively()
        val fixture = WizardFixtures.discover(Path.of("../core/src/test/resources/wizard-fixtures")).single { it.descriptorId == "pit-maven" && it.case == "configured" }
        val project = WizardFixtures.materialize(fixture, root.resolve("fresh clone"))
        val localRepo = root.resolve("local-repo")
        Files.createDirectories(project.resolve(".mvn"))
        Files.writeString(project.resolve(".mvn/maven.config"), "-Dmaven.repo.local=${localRepo.invariantSeparatorsPathString}\n")
        val generated = WizardFixtures.generate(fixture, project)
        assertNull(generated.committed["workspaces"][0]["adapter"]["prepare"], "the wizard writes no prepare step for PIT")
        Files.writeString(project.resolve(ConfigFiles.COMMITTED), ConfigJson.mapper.writeValueAsString(generated.committed))
        Files.writeString(project.resolve(ConfigFiles.LOCAL), ConfigJson.mapper.writeValueAsString(generated.local))
        assertInstanceOf(ExtractionResult.Extracted::class.java, AdapterExtraction.extract(project, AdapterDescriptors.bundled().single { it.id == "pit-maven" }))
        val driver = ConfigDriver(project, "", scratch, mapOf("tests" to ""))
        val result = ContractSuite().check(driver)
        assertTrue(result.passed, result.findings.toString())
        assertTrue(driver.output.any { "PIT mutation score: " in it }, driver.output.toString())
        assertTrue(!Files.exists(localRepo.resolve("pl/rynasiewicz")), "nothing of the listener was installed")
    }

    @Test
    fun `the self-run config covers the core sources as well as the ui sources`() {
        val workspaces = ConfigJson.read(Files.readString(Path.of(".mutation-controller.json")))["workspaces"].toList()
        val roots = workspaces.associate { it["name"].asText() to it["root"].asText() }
        assertEquals("../core", roots["core"])
        assertEquals(".", roots["plugin"])
        assertTrue(Files.isDirectory(Path.of(roots.getValue("core"), "src/main/kotlin")))
    }
}
