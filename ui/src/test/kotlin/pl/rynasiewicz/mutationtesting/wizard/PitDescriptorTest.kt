package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.JsonNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class PitDescriptorTest {
    private fun descriptor(id: String) = AdapterDescriptors.bundled().single { it.id == id }

    private fun strings(node: JsonNode): List<String> = when {
        node.isTextual -> listOf(node.asText())
        else -> node.flatMap(::strings)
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
    fun `testSelection is claimed and the listener snippet forwards tests`(id: String) {
        val descriptor = descriptor(id)
        assertTrue(descriptor.workspace["adapter"]["capabilities"].any { it.asText() == "testSelection" })
        val listener = descriptor.prerequisites.filterIsInstance<Prerequisite.BuildFileContains>().single()
        assertTrue("\"tests\"" in listener.hint || "<tests>" in listener.hint, listener.hint)
    }

    @ParameterizedTest
    @ValueSource(strings = ["pit-gradle", "pit-maven"])
    fun `it does not mutate in place and extracts only the listener`(id: String) {
        val descriptor = descriptor(id)
        assertEquals(false, descriptor.workspace["adapter"]["mutatesInPlace"].asBoolean())
        assertEquals(listOf("listener/**"), descriptor.extractInclude)
        assertTrue(strings(descriptor.workspace).none { it.contains("pl.rynasiewicz") || it.contains("sample.") })
    }

    @org.junit.jupiter.api.Test
    fun `each build tool has its own marker`() {
        assertEquals(listOf("build.gradle.kts", "build.gradle"), descriptor("pit-gradle").markers)
        assertEquals(listOf("pom.xml"), descriptor("pit-maven").markers)
    }

    @org.junit.jupiter.api.Test
    fun `the Gradle listener prerequisite carries the Gradle snippet`() {
        val listener = descriptor("pit-gradle").prerequisites.filterIsInstance<Prerequisite.BuildFileContains>().single()
        assertEquals(listOf("build.gradle.kts", "build.gradle"), listener.files)
        assertTrue("pitest(\"pl.rynasiewicz.mutationtesting:pit-listener:" in listener.hint, listener.hint)
        assertTrue("CONTROLLER_EVENTS" in listener.hint && "Intrinsics" in listener.hint, listener.hint)
        assertTrue(Regex(listener.pattern).containsMatchIn(listener.hint), "the snippet satisfies its own check")
    }

    @org.junit.jupiter.api.Test
    fun `the Maven listener prerequisite carries the Maven snippet`() {
        val listener = descriptor("pit-maven").prerequisites.filterIsInstance<Prerequisite.BuildFileContains>().single()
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
    fun `the Gradle snippet sets targetClasses, which the plugin otherwise derives from project group`() {
        val listener = descriptor("pit-gradle").prerequisites.filterIsInstance<Prerequisite.BuildFileContains>().single()
        assertTrue(Regex("""targetClasses\s*=\s*listOf\("\*"\)""").containsMatchIn(listener.hint), listener.hint)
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
    fun `a directory without a marker is no match`(@org.junit.jupiter.api.io.TempDir dir: java.nio.file.Path) {
        assertEquals(Detection.NoMarker, descriptor("pit-gradle").detect(dir))
    }
}
