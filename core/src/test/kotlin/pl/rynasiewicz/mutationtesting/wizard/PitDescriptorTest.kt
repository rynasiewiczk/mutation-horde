package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

class PitDescriptorTest {
    private fun descriptor(id: String) = AdapterDescriptors.bundled().single { it.id == id }

    private fun listener(id: String) = buildFile(id, "listener")

    private fun engine(id: String) = buildFile(id, "controllerEngine")

    private fun buildFile(id: String, prerequisite: String) =
        descriptor(id).prerequisites.filterIsInstance<Prerequisite.BuildFileContains>().single { it.id == prerequisite }

    private fun strings(node: JsonNode): List<String> = when {
        node.isTextual -> listOf(node.asText())
        else -> node.flatMap(::strings)
    }

    @org.junit.jupiter.api.Test
    fun `every listener version literal in the descriptors equals the version of the listener the plugin bundles`() {
        val bundled = java.io.File("../adapters/pit/listener/build.gradle.kts").readLines()
            .first { it.startsWith("version = ") }.substringAfter('"').substringBefore('"')
        for (id in listOf("pit-gradle", "pit-maven")) {
            val text = strings(descriptor(id).workspace).joinToString(" ") + listener(id).hint
            val named = Regex("""pit-listener-(\d+(?:\.\d+)*)\.jar""").findAll(text).map { it.groupValues[1] }.toSet()
            assertEquals(setOf(bundled), named, "$id names a listener jar other than $bundled")
        }
        val maven = listener("pit-maven")
        assertEquals(bundled, maven.minVersion)
        assertEquals(bundled, maven.supported!!.from)
        assertTrue("<version>$bundled</version>" in maven.hint)
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `it passes the descriptor schema`(id: String) {
        val loaded = AdapterDescriptors.parse(javaClass.getResource("${AdapterDescriptors.RESOURCE_ROOT}/$id.json")!!.readText())
        assertTrue(loaded is DescriptorLoad.Ok, loaded.toString())
        assertEquals("pit", (loaded as DescriptorLoad.Ok).descriptor.adapter)
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `it needs listener 1_1_0, and the hint installs that version`(id: String) {
        val adapter = descriptor(id).workspace["adapter"]
        assertEquals("1.1.2", adapter["minAdapterVersion"].asText())
        val hint = descriptor(id).prerequisites.filterIsInstance<Prerequisite.BuildFileContains>().single { it.id == "listener" }.hint
        if (id == "pit-maven") assertTrue("<version>1.1.4</version>" in hint, hint)
        else assertTrue("pit-listener" !in hint, "the init script supplies the jar, so the snippet names no coordinate: $hint")
        assertTrue("1.0.0</version>" !in hint.replace("<version>1.30.1</version>", "") && "pit-listener:1.0.0" !in hint, hint)
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `the Ignore action writes PIT's marker dialect`(id: String) {
        assertEquals("pit", descriptor(id).workspace["adapter"]["ignoreMarkerDialect"].asText())
    }

    @ParameterizedTest
    @CsvSource("1.0.0,false", "1.0.0+abc123,false", "1.1.2,true", "1.1.2+abc123,true", "1.10.0,true")
    fun `a listener older than 1_1_0 is refused and a newer one runs`(reported: String, runs: Boolean) {
        val problem = pl.rynasiewicz.mutationtesting.controller.AdapterVersions.problem("1.1.2", reported)
        assertEquals(runs, problem == null, problem)
        if (!runs) assertTrue("1.0.0" in problem!! && "1.1.2" in problem, problem)
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `the run argv passes target and tests as variables, no literal class names`(id: String) {
        val adapter = descriptor(id).workspace["adapter"]
        for (run in listOf(adapter["run"], adapter["windows"]["run"])) {
            val argv = run.map { it.asText() }
            assertTrue(argv.any { it.endsWith("target=\${target}") }, argv.toString())
            assertTrue(argv.any { it.endsWith("tests=\${tests}") }, argv.toString())
            assertTrue(argv.none { "targetClasses" in it || "targetTests" in it }, argv.toString())
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `listImports runs the listener jar's ListImports on the workspace, with no compile step and no windows variant`(id: String) {
        val adapter = descriptor(id).workspace["adapter"]
        val argv = adapter["listImports"].map { it.asText() }
        assertEquals(
            listOf(
                "java", "-cp", "\${adapterDir}/lib/pit-listener-1.1.4.jar",
                "pl.rynasiewicz.mutationtesting.pit.ListImports", "--workspace", "\${workspaceRoot}",
            ),
            argv,
        )
        assertTrue(adapter["windows"]["listImports"] == null, "java and the jar path work the same on Windows")
        assertTrue(argv.none { "pitest" in it || "mvnw" in it || "gradlew" in it }, "no build tool and no pitest classes: $argv")
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `the listImports argv passes the argv rules and uses the same jar as run`(id: String) {
        val adapter = descriptor(id).workspace["adapter"]
        val argv = adapter["listImports"].map { it.asText() }
        assertEquals(null, pl.rynasiewicz.mutationtesting.config.ArgvRules.problem(pl.rynasiewicz.mutationtesting.config.Adapter(), argv))
        assertEquals(adapter["run"][2].asText(), argv[2], "listImports and run share the listener jar")
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `testSelection is claimed and the listener snippet forwards tests`(id: String) {
        val descriptor = descriptor(id)
        assertTrue(descriptor.workspace["adapter"]["capabilities"].any { it.asText() == "testSelection" })
        val listener = descriptor.prerequisites.filterIsInstance<Prerequisite.BuildFileContains>().single { it.id == "listener" }
        assertTrue("\"tests\"" in listener.hint || "<tests>" in listener.hint, listener.hint)
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `changedLines is declared so a diff run scopes mutants to the changed lines`(id: String) {
        assertTrue(descriptor(id).workspace["adapter"]["capabilities"].any { it.asText() == "changedLines" })
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `the listener snippet selects the controller mutation engine, which applies the mutator selection`(id: String) {
        val listener = listener(id)
        assertTrue("mutationEngine = \"controller\"" in listener.hint || "<mutationEngine>controller</mutationEngine>" in listener.hint, listener.hint)
    }

    @ParameterizedTest
    @CsvSource("pit-gradle,mutationEngine = \"controller\"", "pit-maven,<mutationEngine>controller</mutationEngine>")
    fun `a build without the controller engine fails its own prerequisite, since the selection would be ignored`(id: String, engineLine: String) {
        val engine = engine(id)
        assertEquals(listOf(if (id == "pit-gradle") "build.gradle.kts" else "pom.xml"), engine.files.take(1))
        assertTrue(Regex(engine.pattern).containsMatchIn(engineLine), "the engine line satisfies the check")
        assertTrue(Regex(engine.pattern).containsMatchIn(engine.hint), "the hint satisfies the check")
        assertTrue(!Regex(engine.pattern).containsMatchIn("mutationEngine = \"gregor\" <mutationEngine>gregor</mutationEngine>"))
        assertTrue("ignored" in engine.hint, engine.hint)
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `the snippets tell PIT not to fail when a mutator include selects no mutant`(id: String) {
        for (hint in listOf(listener(id).hint, engine(id).hint)) {
            assertTrue("failWhenNoMutations = false" in hint || "<failWhenNoMutations>false</failWhenNoMutations>" in hint, hint)
        }
    }

    @ParameterizedTest
    @CsvSource(
        "../adapters/pit/presets/gradle/build.gradle.kts,failWhenNoMutations = false",
        "../validation/jvm/pom.xml,<failWhenNoMutations>false</failWhenNoMutations>",
    )
    fun `the presets set failWhenNoMutations to false`(preset: String, line: String) {
        assertTrue(line in java.nio.file.Path.of(preset).toFile().readText())
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `it does not mutate in place and extracts only the listener`(id: String) {
        val descriptor = descriptor(id)
        assertEquals(false, descriptor.workspace["adapter"]["mutatesInPlace"].asBoolean())
        assertEquals(listOf("listener.init.gradle", "lib/**", "m2/**"), descriptor.extractInclude)
        assertTrue(strings(descriptor.workspace).none { (it.contains("pl.rynasiewicz") && !it.endsWith(".pit.Launcher") && !it.endsWith(".pit.ListImports")) || it.contains("sample.") })
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `it allows one run per workspace, since runs share build output`(id: String) {
        assertEquals(true, descriptor(id).workspace["adapter"]["exclusiveRun"].asBoolean())
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `no per-mutant timeout is written, since PIT never receives one`(id: String) {
        val workspace = descriptor(id).workspace
        assertTrue(workspace["adapter"]["capabilities"].none { it.asText() == "mutantTimeout" })
        assertTrue(workspace.path("defaults").path("timeout").isMissingNode, workspace.toString())
        assertTrue(strings(workspace["adapter"]).none { "\${timeout}" in it })
    }

    @org.junit.jupiter.api.Test
    fun `each build tool has its own marker`() {
        assertEquals(listOf("build.gradle.kts", "build.gradle"), descriptor("pit-gradle").markers)
        assertEquals(listOf("pom.xml"), descriptor("pit-maven").markers)
    }

    @org.junit.jupiter.api.Test
    fun `the Gradle listener prerequisite carries the Gradle snippet`() {
        val listener = descriptor("pit-gradle").prerequisites.filterIsInstance<Prerequisite.BuildFileContains>().single { it.id == "listener" }
        assertEquals(listOf("build.gradle.kts", "build.gradle"), listener.files)
        assertTrue("pit-listener" !in listener.hint && "pitest(" !in listener.hint, "no listener dependency line: ${listener.hint}")
        assertTrue("describe" !in listener.hint, "the init script registers describe: ${listener.hint}")
        assertEquals("CONTROLLER_EVENTS", listener.pattern)
        assertTrue("CONTROLLER_EVENTS" in listener.hint && "Intrinsics" in listener.hint, listener.hint)
        assertTrue(Regex(listener.pattern).containsMatchIn(listener.hint), "the snippet satisfies its own check")
    }

    @org.junit.jupiter.api.Test
    fun `the Maven listener prerequisite carries the Maven snippet`() {
        val listener = descriptor("pit-maven").prerequisites.filterIsInstance<Prerequisite.BuildFileContains>().single { it.id == "listener" }
        assertEquals(listOf("pom.xml"), listener.files)
        assertTrue("<artifactId>pit-listener</artifactId>" in listener.hint, listener.hint)
        assertTrue("<param>CONTROLLER_EVENTS</param>" in listener.hint, listener.hint)
        assertTrue(Regex(listener.pattern).containsMatchIn(listener.hint), "the snippet satisfies its own check")
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `the java prerequisite asks for the listener's toolchain version`(id: String) {
        val build = java.nio.file.Path.of("../adapters/pit/listener/build.gradle.kts").toFile().readText()
        val toolchain = Regex("""languageVersion\s*=\s*JavaLanguageVersion\.of\((\d+)\)""").find(build)!!.groupValues[1]
        val java = descriptor(id).prerequisites.filterIsInstance<Prerequisite.Tool>().single { it.id == "java" }
        assertEquals(toolchain, java.minVersion)
        assertTrue("JDK $toolchain" in java.hint, java.hint)
    }

    @org.junit.jupiter.api.Test
    fun `the Gradle snippet sets targetClasses explicitly, which the plugin otherwise derives from project group`() {
        val listener = descriptor("pit-gradle").prerequisites.filterIsInstance<Prerequisite.BuildFileContains>().single { it.id == "listener" }
        assertTrue(Regex("""targetClasses\s*=\s*listOf\("[a-z.]+\.\*"\)""").containsMatchIn(listener.hint), listener.hint)
        assertTrue(Regex(listener.pattern).containsMatchIn(listener.hint), "the snippet satisfies its own check")
    }

    @org.junit.jupiter.api.Test
    fun `an Android Gradle project is not a pit-gradle root`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        java.nio.file.Files.writeString(dir.resolve("build.gradle.kts"), "plugins {\n    id(\"com.android.application\")\n}\n")
        val result = descriptor("pit-gradle").detect(dir)
        assertTrue(result is Detection.Skipped, result.toString())
        assertTrue("Android" in (result as Detection.Skipped).reason, result.reason)
    }

    @org.junit.jupiter.api.Test
    fun `a multi-module Gradle build is not a pit-gradle root`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        java.nio.file.Files.writeString(dir.resolve("build.gradle.kts"), "plugins { kotlin(\"jvm\") }\n")
        java.nio.file.Files.writeString(dir.resolve("settings.gradle.kts"), "rootProject.name = \"x\"\ninclude(\":app\", \":lib\")\n")
        assertTrue(descriptor("pit-gradle").detect(dir) is Detection.Skipped)
    }

    @org.junit.jupiter.api.Test
    fun `a plain Gradle Kotlin project still matches`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        java.nio.file.Files.writeString(dir.resolve("build.gradle.kts"), "plugins { kotlin(\"jvm\") version \"2.1.0\" }\n")
        java.nio.file.Files.writeString(dir.resolve("settings.gradle.kts"), "rootProject.name = \"x\"\n")
        assertEquals(Detection.Match, descriptor("pit-gradle").detect(dir))
    }

    @org.junit.jupiter.api.Test
    fun `an Android module using a version-catalog plugin alias is not a pit-gradle root`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        java.nio.file.Files.writeString(dir.resolve("build.gradle.kts"), "plugins {\n    alias(libs.plugins.android.application)\n}\n")
        val result = descriptor("pit-gradle").detect(dir)
        assertTrue(result is Detection.Skipped && "Android" in result.reason, result.toString())
    }

    @org.junit.jupiter.api.Test
    fun `a module with an android block is not a pit-gradle root`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        java.nio.file.Files.writeString(dir.resolve("build.gradle"), "plugins { id 'x' }\nandroid {\n    namespace 'a.b'\n}\n")
        assertTrue(descriptor("pit-gradle").detect(dir) is Detection.Skipped)
    }

    @org.junit.jupiter.api.Test
    fun `a module below a multi-module Gradle root is not a pit-gradle root`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        java.nio.file.Files.writeString(dir.resolve("settings.gradle.kts"), "include(\":app\")\n")
        val app = java.nio.file.Files.createDirectories(dir.resolve("app"))
        java.nio.file.Files.writeString(app.resolve("build.gradle.kts"), "plugins { kotlin(\"jvm\") }\n")
        val result = descriptor("pit-gradle").detect(app)
        assertTrue(result is Detection.Skipped && "Multi-module" in result.reason, result.toString())
    }

    @org.junit.jupiter.api.Test
    fun `a Maven aggregator and its modules are not pit-maven roots`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        java.nio.file.Files.writeString(dir.resolve("pom.xml"), "<project><modules><module>core</module></modules></project>")
        val core = java.nio.file.Files.createDirectories(dir.resolve("core"))
        java.nio.file.Files.writeString(core.resolve("pom.xml"), "<project><artifactId>core</artifactId></project>")
        assertTrue(descriptor("pit-maven").detect(dir) is Detection.Skipped)
        assertTrue(descriptor("pit-maven").detect(core) is Detection.Skipped)
    }

    @org.junit.jupiter.api.Test
    fun `a single-module Maven project still matches`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        java.nio.file.Files.writeString(dir.resolve("pom.xml"), "<project><artifactId>x</artifactId></project>")
        assertEquals(Detection.Match, descriptor("pit-maven").detect(dir))
    }

    @org.junit.jupiter.api.Test
    fun `a Kotlin Maven project is not a pit-maven root, the preset being Java-only`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        java.nio.file.Files.writeString(
            dir.resolve("pom.xml"),
            "<project><build><plugins><plugin><artifactId>kotlin-maven-plugin</artifactId></plugin></plugins></build></project>",
        )
        val result = descriptor("pit-maven").detect(dir)
        assertTrue(result is Detection.Skipped && "Kotlin" in result.reason, result.toString())
        assertTrue("Java" in descriptor("pit-maven").displayName)
        assertTrue(strings(descriptor("pit-maven").workspace["sources"]).none { ".kt" in it })
    }

    @org.junit.jupiter.api.Test
    fun `the Maven snippet sets targetClasses to every class, matching Gradle`() {
        val listener = descriptor("pit-maven").prerequisites.filterIsInstance<Prerequisite.BuildFileContains>().single { it.id == "listener" }
        assertTrue(Regex("""<targetClasses>\s*<param>\*</param>\s*</targetClasses>""").containsMatchIn(listener.hint), listener.hint)
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource("pit-gradle,gradlew", "pit-maven,mvnw")
    fun `the build wrapper the run argv calls is a file prerequisite`(id: String, wrapper: String) {
        val descriptor = descriptor(id)
        val file = descriptor.prerequisites.filterIsInstance<Prerequisite.File>().single()
        assertEquals("\${workspaceRoot}/$wrapper", file.path)
        assertEquals("--wrapper=${file.path}", descriptor.workspace["adapter"]["run"].map { it.asText() }.single { it.startsWith("--wrapper=") })
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `baselineRuns is declared and the run goes through the launcher with PIT's own argv after the separator`(id: String) {
        val adapter = descriptor(id).workspace["adapter"]
        assertTrue(adapter["capabilities"].any { it.asText() == "baselineRuns" })
        for (os in listOf(adapter["run"], adapter["windows"]["run"])) {
            val argv = os.map { it.asText() }
            assertEquals(listOf("java", "-cp"), argv.take(2))
            assertEquals("pl.rynasiewicz.mutationtesting.pit.Launcher", argv[3])
            assertTrue(argv[2].endsWith("/lib/pit-listener-1.1.4.jar"), argv.toString())
            assertTrue(argv.any { it == "--build=" + id.removePrefix("pit-") }, argv.toString())
            assertTrue(argv.any { it == "--tests=\${tests}" }, argv.toString())
            val pit = argv.drop(argv.indexOf("--") + 1)
            assertTrue(pit.any { it == "pitest" || it == "org.pitest:pitest-maven:mutationCoverage" }, pit.toString())
        }
    }

    @org.junit.jupiter.api.Test
    fun `a directory without a marker is no match`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        assertEquals(Detection.NoMarker, descriptor("pit-gradle").detect(dir))
    }

    @org.junit.jupiter.api.Test
    fun `the Gradle route has no prepare, and run and describe pass the init script with -I before the task`() {
        val adapter = descriptor("pit-gradle").workspace["adapter"]
        assertTrue(adapter["prepare"] == null && adapter["windows"]["prepare"] == null, "nothing is built or published on the user's machine")
        for ((argv, wrapper) in listOf(
            adapter["describe"] to "gradlew", adapter["run"] to "gradlew", adapter["windows"]["describe"] to "gradlew.bat", adapter["windows"]["run"] to "gradlew.bat",
        )) {
            val args = argv.map { it.asText() }
            val at = args.indexOf("\${workspaceRoot}/$wrapper")
            assertEquals(listOf("-I", "\${adapterDir}/listener.init.gradle"), args.subList(at + 1, at + 3), args.toString())
        }
    }

    @org.junit.jupiter.api.Test
    fun `the init script adds the bundled jar to pitest and registers describe unless the build has its own`() {
        val script = java.nio.file.Path.of("../adapters/pit/listener.init.gradle").toFile().readText()
        assertTrue("lib" in script && "pit-listener-" in script && "'pitest'" in script, script)
        assertTrue("withId('info.solidsoft.pitest')" in script, script)
        assertTrue("describe" in script && "tasks.names" in script, script)
        assertTrue("1.1.4" !in script, "the version comes from the file name")
    }

    @org.junit.jupiter.api.Test
    fun `the Gradle snippet names a base package, since a star target crashes PIT's coverage step`() {
        val hint = listener("pit-gradle").hint
        assertTrue("targetClasses = listOf(\"your.base.package.*\")" in hint && "listOf(\"*\")" !in hint, hint)
    }

    @org.junit.jupiter.api.Test
    fun `the Maven route has no prepare, passes the bundled repository as the local repository tail, and uses no file URL`() {
        val adapter = descriptor("pit-maven").workspace["adapter"]
        assertTrue(adapter["prepare"] == null && adapter["windows"]["prepare"] == null, "nothing is built or installed on the user's machine")
        for ((argv, wrapper) in listOf(
            adapter["describe"] to "mvnw", adapter["run"] to "mvnw", adapter["windows"]["describe"] to "mvnw.cmd", adapter["windows"]["run"] to "mvnw.cmd",
        )) {
            val args = argv.map { it.asText() }
            val at = args.indexOf("\${workspaceRoot}/$wrapper")
            assertEquals("-Dmaven.repo.local.tail=\${adapterDir}/m2", args[at + 1], args.toString())
        }
        assertTrue(strings(descriptor("pit-maven").workspace).none { "file://" in it } && "file://" !in listener("pit-maven").hint)
    }

    @org.junit.jupiter.api.Test
    fun `the Maven route requires Maven 3_9_0 from the wrapper, and a pom naming a listener older than the bundled one is Too old`() {
        val wrapper = descriptor("pit-maven").prerequisites.filterIsInstance<Prerequisite.BuildFileContains>().single { it.id == "mavenWrapper" }
        assertEquals(listOf(".mvn/wrapper/maven-wrapper.properties"), wrapper.files)
        assertEquals("3.9.0", wrapper.minVersion)
        assertEquals("1.1.4", listener("pit-maven").minVersion, "m2/ holds only the bundled listener, so an older pom cannot resolve")
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `the PIT version is declared as 1_30_x, read from the build`(id: String) {
        val p = descriptor(id).prerequisites.filterIsInstance<Prerequisite.BuildFileContains>().single { it.id == "pitest" }
        assertEquals(SupportedRange("1.30.0", "1.31.0", "1.30.x"), p.supported)
        assertTrue("1.30.1" in p.hint, p.hint)
    }
}
