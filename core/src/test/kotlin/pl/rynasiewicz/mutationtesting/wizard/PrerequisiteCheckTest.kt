package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import pl.rynasiewicz.mutationtesting.config.Os
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.writeText

class PrerequisiteCheckTest {
    @TempDir
    lateinit var root: Path

    private val dart = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }
    private val pit = AdapterDescriptors.bundled().single { it.id == "pit-gradle" }

    private val calls = mutableListOf<List<String>>()

    private fun probe(vararg outputs: Pair<String, VersionProbe.Output>) = VersionProbe { argv, _, _ ->
        calls += argv
        outputs.toMap()[argv.first()] ?: VersionProbe.Output.NotStarted
    }

    private fun ok(stdout: String, stderr: String = "", exit: Int = 0) = VersionProbe.Output.Exited(exit, stdout, stderr)

    private fun check(descriptor: AdapterDescriptor, probe: VersionProbe, os: Os = Os.LINUX) =
        PrerequisiteCheck.check(descriptor, root, os, probe).associateBy { it.prerequisite.id }

    private val dartTools = arrayOf("dart_mutant" to ok("dart_mutant 0.5.1\n"), "flutter" to ok("Flutter 3.38.1 channel stable\n"))

    @Test
    fun `a tool on PATH with a matching version is ok and reports it`() {
        val r = check(dart, probe(*dartTools))

        assertEquals(PrerequisiteCheck.Status.OK, r.getValue("flutter").status)
        assertEquals("3.38.1", r.getValue("flutter").found)
    }

    @Test
    fun `a missing tool carries the exact hint command`() {
        val r = check(dart, probe("flutter" to ok("Flutter 3.38.1")))

        assertEquals(PrerequisiteCheck.Status.MISSING, r.getValue("dartMutant").status)
        assertTrue(r.getValue("dartMutant").hint.startsWith("Install dart_mutant 0.5.1"), r.getValue("dartMutant").hint)
    }

    @Test
    fun `a version below the minimum is flagged with the hint`() {
        val r = check(pit, probe("java" to ok("", "openjdk version \"17.0.2\" 2022-01-18\n")))

        assertEquals(PrerequisiteCheck.Status.TOO_OLD, r.getValue("java").status)
        assertEquals("17.0.2", r.getValue("java").found)
        assertTrue("JDK 21" in r.getValue("java").hint)
    }

    @Test
    fun `only a version below the minimum is flagged`() {
        for (version in listOf("21", "21.0.1", "25.0.1")) {
            val r = check(pit, probe("java" to ok("", "openjdk version \"$version\"\n")))
            assertEquals(PrerequisiteCheck.Status.OK, r.getValue("java").status, version)
        }
        val old = check(pit, probe("java" to ok("", "java version \"1.8.0_351\"\n")))
        assertEquals(PrerequisiteCheck.Status.TOO_OLD, old.getValue("java").status)
    }

    @Test
    fun `the version is read from stderr when stdout is empty`() {
        val r = check(pit, probe("java" to ok("", "openjdk version \"21.0.4\"\n")))

        assertEquals("21.0.4", r.getValue("java").found)
    }

    @Test
    fun `empty or garbled version output counts as missing`() {
        for (garbled in listOf("", "command not recognised\n", "\u0000\u0001")) {
            val r = check(dart, probe("dart_mutant" to ok(garbled), "flutter" to ok("Flutter 3.38.1")))
            assertEquals(PrerequisiteCheck.Status.MISSING, r.getValue("dartMutant").status, garbled)
        }
    }

    @Test
    fun `a version command that times out counts as missing`() {
        val r = check(dart, probe("dart_mutant" to VersionProbe.Output.TimedOut, "flutter" to ok("Flutter 3.38.1")))

        assertEquals(PrerequisiteCheck.Status.MISSING, r.getValue("dartMutant").status)
        assertTrue("timed out" in r.getValue("dartMutant").detail!!)
    }

    @Test
    fun `a non-zero exit with valid-looking stdout counts as missing`() {
        val r = check(dart, probe("dart_mutant" to ok("dart_mutant 0.5.1", exit = 1), "flutter" to ok("Flutter 3.38.1")))

        assertEquals(PrerequisiteCheck.Status.MISSING, r.getValue("dartMutant").status)
    }

    @Test
    fun `only the descriptor's version commands run, never an install`() {
        check(dart, probe(*dartTools))
        check(pit, probe())

        assertEquals(listOf(listOf("dart_mutant", "--version"), listOf("flutter", "--version"), listOf("java", "-version")), calls)
    }

    @Test
    fun `the Windows executable replaces argv0 on Windows`() {
        check(dart, probe("dart_mutant" to ok("dart_mutant 0.5.1"), "flutter.bat" to ok("Flutter 3.38.1")), Os.WINDOWS)

        assertEquals(listOf("dart_mutant", "flutter.bat"), calls.map { it.first() })
    }

    @Test
    fun `on Windows a tool installed as an exe is found when its bat cannot start`() {
        val r = check(dart, probe("dart_mutant" to ok("dart_mutant 0.5.1"), "flutter" to ok("Flutter 3.38.1")), Os.WINDOWS)

        assertEquals(PrerequisiteCheck.Status.OK, r.getValue("flutter").status)
        assertEquals(listOf("dart_mutant", "flutter.bat", "flutter"), calls.map { it.first() })
    }

    @Test
    fun `on Windows a tool neither as bat nor as exe is missing, naming the bat`() {
        val r = check(dart, probe("dart_mutant" to ok("dart_mutant 0.5.1")), Os.WINDOWS)

        assertEquals(PrerequisiteCheck.Status.MISSING, r.getValue("flutter").status)
        assertEquals("flutter.bat --version could not be started", r.getValue("flutter").detail)
    }

    @Test
    fun `a file prerequisite resolves variables in its path and hint`() {
        val missing = check(dart, probe(*dartTools)).getValue("adapterPubGet")
        assertEquals(PrerequisiteCheck.Status.MISSING, missing.status)
        assertEquals("cd ${root.resolve(".mutation/adapters/dart_mutant")} && dart pub get", missing.hint)

        val config = root.resolve(".mutation/adapters/dart_mutant/.dart_tool/package_config.json")
        Files.createDirectories(config.parent)
        config.writeText("{}")
        assertEquals(PrerequisiteCheck.Status.OK, check(dart, probe(*dartTools)).getValue("adapterPubGet").status)
    }

    @Test
    fun `a build-file prerequisite checks the first existing candidate`() {
        root.resolve("build.gradle.kts").writeText("plugins { java }\n")
        assertEquals(PrerequisiteCheck.Status.MISSING, check(pit, probe()).getValue("listener").status)

        root.resolve("build.gradle.kts").writeText("pitest { outputFormats = listOf(\"CONTROLLER_EVENTS\") }\n")
        assertEquals(PrerequisiteCheck.Status.OK, check(pit, probe()).getValue("listener").status)
    }

    @Test
    fun `the process probe kills a hung command and reports a timeout`() {
        val hang = if (Os.current() == Os.WINDOWS) listOf("ping", "-n", "60", "127.0.0.1") else listOf("sleep", "60")
        val started = System.nanoTime()

        val out = VersionProbe.process().run(hang, Duration.ofMillis(500), null)

        assertEquals(VersionProbe.Output.TimedOut, out)
        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(20))
    }

    @Test
    fun `the process probe reports an unknown executable as not started`() {
        assertEquals(VersionProbe.Output.NotStarted, VersionProbe.process().run(listOf("no-such-tool-xyz-123"), Duration.ofSeconds(5), null))
    }

    @Test
    fun `a tool's own timeout overrides the default, and flutter gets a longer one for a cold start`() {
        val timeouts = mutableMapOf<String, java.time.Duration>()
        val recording = VersionProbe { argv, timeout, _ -> timeouts[argv.first()] = timeout; dartTools.toMap().getValue(argv.first()) }

        PrerequisiteCheck.check(dart, root, Os.LINUX, recording)

        assertEquals(PrerequisiteCheck.DEFAULT_TIMEOUT, timeouts["dart_mutant"])
        assertTrue(timeouts.getValue("flutter") > PrerequisiteCheck.DEFAULT_TIMEOUT, timeouts.toString())
    }

    @Test
    fun `output printed before a leftover child keeps the pipe open is still read`() {
        // The shell prints the version and exits; its background child holds stdout open past the grace.
        val argv = if (Os.current() == Os.WINDOWS) {
            listOf("cmd", "/c", "echo Flutter 3.38.1& start /b ping -n 8 127.0.0.1 >nul")
        } else {
            listOf("sh", "-c", "echo Flutter 3.38.1; sleep 8 &")
        }

        val out = VersionProbe.process().run(argv, java.time.Duration.ofSeconds(5), null)

        val exited = out as VersionProbe.Output.Exited
        assertTrue("Flutter 3.38.1" in exited.stdout, exited.stdout)
    }

    @Test
    fun `an escaped reference in a hint stays a literal snippet, an unescaped one expands`() {
        val pom = AdapterDescriptors.bundled().single { it.id == "pit-maven" }

        val hint = check(pom, probe()).getValue("listener").hint

        assertTrue("<workspaceRoot>\${workspaceRoot}</workspaceRoot>" in hint, hint)
        assertTrue(root.toString() !in hint, hint)
    }

    private fun setupFile(satisfiedBy: SatisfiedBy?) = dart.copy(
        prerequisites = listOf(Prerequisite.File("made", "made by setup", "run setup", "\${workspaceRoot}/made.txt", satisfiedBy = satisfiedBy)),
    )

    private fun statusOf(descriptor: AdapterDescriptor, beforeSetup: Boolean) =
        PrerequisiteCheck.check(descriptor, root, Os.LINUX, probe(), beforeSetup = beforeSetup).single().status

    @Test
    fun `a missing prerequisite that setup creates will run in setup when probed before setup`() {
        assertEquals(PrerequisiteCheck.Status.WILL_RUN_IN_SETUP, statusOf(setupFile(SatisfiedBy.SETUP), beforeSetup = true))
    }

    @Test
    fun `a present prerequisite that setup creates is ok before setup`() {
        root.resolve("made.txt").writeText("x")

        assertEquals(PrerequisiteCheck.Status.OK, statusOf(setupFile(SatisfiedBy.SETUP), beforeSetup = true))
    }

    @Test
    fun `a missing prerequisite that setup creates is missing once setup has run`() {
        assertEquals(PrerequisiteCheck.Status.MISSING, statusOf(setupFile(SatisfiedBy.SETUP), beforeSetup = false))
    }

    @Test
    fun `a missing prerequisite without satisfiedBy stays missing before setup`() {
        assertEquals(PrerequisiteCheck.Status.MISSING, statusOf(setupFile(null), beforeSetup = true))
        val r = PrerequisiteCheck.check(dart, root, Os.LINUX, probe(*dartTools), beforeSetup = true)
        assertTrue(r.none { it.prerequisite.satisfiedBy == null && it.status == PrerequisiteCheck.Status.WILL_RUN_IN_SETUP })
    }

    private val pitMaven = AdapterDescriptors.bundled().single { it.id == "pit-maven" }

    private fun wrapper(version: String?) {
        val file = root.resolve(".mvn/wrapper/maven-wrapper.properties")
        java.nio.file.Files.createDirectories(file.parent)
        if (version != null) file.writeText("distributionUrl=https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/$version/apache-maven-$version-bin.zip\n")
    }

    @Test
    fun `a Maven wrapper older than 3_9_0 is Too old, which the listener route needs, and 3_9_0 and newer pass`() {
        wrapper("3.8.8")
        val old = check(pitMaven, probe()).getValue("mavenWrapper")
        assertEquals(PrerequisiteCheck.Status.TOO_OLD, old.status)
        assertEquals("3.8.8", old.found)
        assertEquals("Too old (need \u2265 3.9.0)", PrerequisiteGuide.statusLabel(old))
        for (version in listOf("3.9.0", "3.9.11", "4.0.0")) {
            wrapper(version)
            assertEquals(PrerequisiteCheck.Status.OK, check(pitMaven, probe()).getValue("mavenWrapper").status, version)
        }
    }

    @Test
    fun `a missing Maven wrapper properties file, or one naming no version, is Missing and not a pass`() {
        assertEquals(PrerequisiteCheck.Status.MISSING, check(pitMaven, probe()).getValue("mavenWrapper").status)
        wrapper(null)
        root.resolve(".mvn/wrapper/maven-wrapper.properties").writeText("distributionUrl=https://example.com/maven.zip\n")
        assertEquals(PrerequisiteCheck.Status.MISSING, check(pitMaven, probe()).getValue("mavenWrapper").status)
    }

    private fun pom(version: String) = root.resolve("pom.xml").writeText(
        "<dependency><groupId>pl.rynasiewicz.mutationtesting</groupId><artifactId>pit-listener</artifactId>\n<version>$version</version></dependency>\n",
    )

    @Test
    fun `a pom naming an older listener than the one bundled is Too old and gets the updated snippet`() {
        pom("1.1.0")
        val old = check(pitMaven, probe()).getValue("listener")
        assertEquals(PrerequisiteCheck.Status.TOO_OLD, old.status)
        assertEquals("1.1.0", old.found)
        assertTrue("<version>1.1.4</version>" in old.hint, old.hint)
        pom("1.1.4")
        assertEquals(PrerequisiteCheck.Status.OK, check(pitMaven, probe()).getValue("listener").status)
    }

    @Test
    fun `a pom naming a newer listener than the bundled one warns, since m2 holds only the bundled one`() {
        pom("1.1.5")
        val newer = check(pitMaven, probe()).getValue("listener")
        assertEquals(PrerequisiteCheck.Status.OK, newer.status)
        assertEquals("1.1.5", newer.found)
        assertTrue(newer.warning != null, "a listener the repository tail cannot resolve must be flagged")
    }

    @Test
    fun `a pom naming the listener twice is judged by its lowest and highest version, not the first`() {
        val twice = { first: String, second: String ->
            root.resolve("pom.xml").writeText(
                "<artifactId>pit-listener</artifactId><version>$first</version><artifactId>pit-listener</artifactId><version>$second</version>",
            )
            check(pitMaven, probe()).getValue("listener")
        }
        assertEquals(PrerequisiteCheck.Status.TOO_OLD, twice("1.1.4", "1.1.3").status)
        assertTrue(twice("1.1.4", "1.1.6").warning != null)
        assertEquals(null, twice("1.1.4", "1.1.4").warning)
    }

    private fun supportedTool(version: String) = check(dart, probe("dart_mutant" to ok("dart_mutant $version"), "flutter" to ok("Flutter 3.38.1"))).getValue("dartMutant")

    @Test
    fun `a tool inside its supported range has no warning and one outside is still ok, with a warning that names the range`() {
        val inside = supportedTool("0.5.1")
        assertEquals(PrerequisiteCheck.Status.OK, inside.status)
        assertNull(inside.warning)
        for (version in listOf("0.5.0", "0.5.2", "0.6.0", "1.0.0")) {
            val outside = supportedTool(version)
            assertEquals(PrerequisiteCheck.Status.OK, outside.status, "an unsupported version never blocks: $version")
            assertEquals(version, outside.found)
            assertTrue("0.5.1" in outside.warning!!, outside.warning)
        }
    }

    private fun pitestVersion(line: String): PrerequisiteCheck.Result {
        root.resolve("build.gradle.kts").writeText(line + "\n")
        return check(pit, probe()).getValue("pitest")
    }

    @Test
    fun `a PIT version in the build file outside 1_30_x warns and is still ok, and a build naming none is missing`() {
        for (version in listOf("1.30.0", "1.30.1", "1.30.9")) {
            val r = pitestVersion("pitest { pitestVersion = \"$version\" }")
            assertEquals(PrerequisiteCheck.Status.OK, r.status, version)
            assertNull(r.warning, version)
        }
        for (version in listOf("1.29.5", "1.31.0", "2.0.0")) {
            val r = pitestVersion("pitest { pitestVersion = \"$version\" }")
            assertEquals(PrerequisiteCheck.Status.OK, r.status, version)
            assertTrue("1.30.x" in r.warning!!, r.warning)
        }
        assertEquals(PrerequisiteCheck.Status.MISSING, pitestVersion("pitest { }").status)
    }

    @Test
    fun `the Maven PIT version is read from the pitest-maven plugin`() {
        root.resolve("pom.xml").writeText("<plugin><artifactId>pitest-maven</artifactId>\n<version>1.31.0</version></plugin>\n")
        val r = check(AdapterDescriptors.bundled().single { it.id == "pit-maven" }, probe()).getValue("pitest")
        assertEquals("1.31.0", r.found)
        assertTrue("1.30.x" in r.warning!!, r.warning)
    }

    @Test
    fun `Stryker NET below 5 is still too old and above 5 x warns without blocking`() {
        val stryker = AdapterDescriptors.bundled().single { it.id == "stryker-net" }
        val toolList = { v: String -> probe("dotnet" to ok("Package Id      Version      Commands\n-----\ndotnet-stryker  $v  dotnet-stryker\n")) }
        assertEquals(PrerequisiteCheck.Status.TOO_OLD, check(stryker, toolList("4.9.0")).getValue("strykerNet").status)
        assertNull(check(stryker, toolList("5.3.1")).getValue("strykerNet").warning)
        val six = check(stryker, toolList("6.0.0")).getValue("strykerNet")
        assertEquals(PrerequisiteCheck.Status.OK, six.status)
        assertTrue("5.x" in six.warning!!, six.warning)
    }

    @Test
    fun `the Maven PIT version may come from a pitestVersion property`() {
        val maven = AdapterDescriptors.bundled().single { it.id == "pit-maven" }
        root.resolve("pom.xml").writeText("<properties><pitestVersion>1.30.1</pitestVersion></properties><artifactId>pitest-maven</artifactId><version>${'$'}{pitestVersion}</version>\n")
        val ok = check(maven, probe()).getValue("pitest")
        assertEquals("1.30.1", ok.found)
        assertNull(ok.warning)
    }

    private fun refusing(descriptor: AdapterDescriptor, id: String) = descriptor.copy(
        prerequisites = descriptor.prerequisites.map { p ->
            if (p is Prerequisite.Tool && p.id == id) p.copy(supported = p.supported!!.copy(refuseOutsideMajor = true)) else p
        },
    )

    @Test
    fun `with refuseOutsideMajor a different major is Unsupported and blocks, while the same major only warns`() {
        val strict = refusing(AdapterDescriptors.bundled().single { it.id == "stryker-net" }, "strykerNet")
        fun at(version: String) = check(strict, probe("dotnet" to ok("Package Id      Version      Commands\n-----\ndotnet-stryker  $version  dotnet-stryker\n"))).getValue("strykerNet")
        assertEquals(PrerequisiteCheck.Status.OK, at("5.3.1").status)
        assertNull(at("5.3.1").warning)
        val sameMajor = at("5.99.0")
        assertEquals(PrerequisiteCheck.Status.OK, sameMajor.status)
        val newer = at("6.0.0")
        assertEquals(PrerequisiteCheck.Status.UNSUPPORTED, newer.status)
        assertTrue("5.x" in newer.detail!!, newer.detail)
        assertEquals("Unsupported version 6.0.0 (need 5.x)", PrerequisiteGuide.statusLabel(newer))
    }

    @Test
    fun `the refusal is off in every bundled descriptor, so no bundled adapter blocks on a version`() {
        val flagged = AdapterDescriptors.bundled().flatMap { d ->
            d.prerequisites.mapNotNull { p ->
                when (p) {
                    is Prerequisite.Tool -> p.supported?.takeIf { it.refuseOutsideMajor }?.let { "${d.id}/${p.id}" }
                    is Prerequisite.BuildFileContains -> p.supported?.takeIf { it.refuseOutsideMajor }?.let { "${d.id}/${p.id}" }
                    else -> null
                }
            }
        }
        assertEquals(emptyList<String>(), flagged)
    }
}
