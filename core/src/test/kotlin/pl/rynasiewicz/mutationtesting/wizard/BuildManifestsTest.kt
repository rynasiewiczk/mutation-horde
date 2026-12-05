package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import pl.rynasiewicz.mutationtesting.config.TestFiles
import pl.rynasiewicz.mutationtesting.config.Workspace
import pl.rynasiewicz.mutationtesting.controller.ReuseInputs
import pl.rynasiewicz.mutationtesting.controller.Watch
import java.nio.file.Files
import java.nio.file.Path

/** The build and dependency files each bundled descriptor lists as `tests.manifests`, so an edit to one is Outdated. */
class BuildManifestsTest {
    @TempDir
    lateinit var root: Path

    private fun globs(id: String): List<String> =
        AdapterDescriptors.bundled().single { it.id == id }.workspace["tests"]["manifests"].map { it.asText() }

    private fun write(path: String, text: String) {
        val file = root.resolve(path)
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
    }

    @Test
    fun `each descriptor lists exactly its build and dependency files`() {
        for ((id, entries) in EXPECTED) assertEquals(entries.map { it.glob }, globs(id), id)
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("samples")
    fun `every entry matches its sample file and an edit changes the fingerprint`(id: String, glob: String, sample: String) {
        assertTrue(glob in globs(id), "$glob is not declared by $id")
        write(sample, "one")
        val before = Watch.fingerprint(root, listOf(glob))
        assertEquals(setOf(sample), before.keys, "$glob should match $sample")
        write(sample, "two")
        assertTrue(before != Watch.fingerprint(root, listOf(glob)), "$sample edit must change the fingerprint")
    }

    @Test
    fun `editing a build file marks the workspace outdated and an unrelated file does not`() {
        for ((id, entries) in EXPECTED) for (entry in entries) {
            val dir = root.resolve("$id-${entry.glob.hashCode()}")
            val workspace = Workspace(tests = TestFiles(manifests = globs(id)))
            fun manifests() = ReuseInputs.current(workspace, dir, emptyMap(), emptyList()).manifests
            Files.createDirectories(dir)
            Files.writeString(dir.resolve("README.md"), "x")
            val none = manifests()
            Files.writeString(dir.resolve("README.md"), "y")
            Files.createDirectories(dir.resolve("src"))
            Files.writeString(dir.resolve("src/Anything.java"), "z")
            assertEquals(none, manifests(), "$id: an unrelated file must not change the manifests")
            val path = dir.resolve(entry.samples.first())
            Files.createDirectories(path.parent)
            Files.writeString(path, "1")
            val first = manifests()
            Files.writeString(path, "2")
            assertTrue(first != manifests(), "$id: ${entry.samples.first()} must change the manifests")
        }
    }

    @Test
    fun `globs with no match leave the fingerprint empty and unchanged`() {
        for ((id, _) in EXPECTED) assertEquals(emptyMap<String, String>(), Watch.fingerprint(root, globs(id)), id)
        write("src/main/Other.txt", "x")
        for ((id, _) in EXPECTED) assertEquals(emptyMap<String, String>(), Watch.fingerprint(root, globs(id)), id)
    }

    @Test
    fun `the dart_mutant manifests are unchanged`() {
        assertEquals(listOf("pubspec.lock", "analysis_options.yaml"), globs("dart_mutant"))
    }

    private class Entry(val glob: String, val samples: List<String>)

    companion object {
        /** The glob and the files it must match: a root-level file for each brace-form glob, plus nested ones. */
        private val STRYKERJS = listOf(
            Entry("{package.json,**/package.json}", listOf("package.json", "web/package.json")),
            Entry("{package-lock.json,**/package-lock.json}", listOf("package-lock.json", "web/package-lock.json")),
            Entry("{pnpm-lock.yaml,**/pnpm-lock.yaml}", listOf("pnpm-lock.yaml", "web/pnpm-lock.yaml")),
            Entry("{yarn.lock,**/yarn.lock}", listOf("yarn.lock", "web/yarn.lock")),
            Entry("{stryker.config.*,**/stryker.config.*}", listOf("stryker.config.mjs", "web/stryker.config.json")),
            Entry("{.stryker.conf.*,**/.stryker.conf.*}", listOf(".stryker.conf.js", "web/.stryker.conf.json")),
            Entry("{tsconfig*.json,**/tsconfig*.json}", listOf("tsconfig.json", "web/tsconfig.build.json")),
        )

        private val EXPECTED = mapOf(
            "strykerjs-js" to STRYKERJS,
            "strykerjs-ts" to STRYKERJS,
            "pit-maven" to listOf(Entry("{pom.xml,**/pom.xml}", listOf("pom.xml", "core/pom.xml")), Entry(".mvn/wrapper/maven-wrapper.properties", listOf(".mvn/wrapper/maven-wrapper.properties"))),
            "pit-gradle" to listOf(
                Entry("{build.gradle,**/build.gradle}", listOf("build.gradle", "app/build.gradle")),
                Entry("{build.gradle.kts,**/build.gradle.kts}", listOf("build.gradle.kts", "app/build.gradle.kts")),
                Entry("{settings.gradle,**/settings.gradle}", listOf("settings.gradle", "app/settings.gradle")),
                Entry("{settings.gradle.kts,**/settings.gradle.kts}", listOf("settings.gradle.kts", "app/settings.gradle.kts")),
                Entry("gradle.properties", listOf("gradle.properties")),
                Entry("gradle/libs.versions.toml", listOf("gradle/libs.versions.toml")),
                Entry("gradle/wrapper/gradle-wrapper.properties", listOf("gradle/wrapper/gradle-wrapper.properties")),
                Entry("{gradle.lockfile,**/*.lockfile}", listOf("gradle.lockfile", "app/gradle.lockfile", "app/locks/deps.lockfile")),
            ),
            "stryker-net" to listOf(
                Entry("{*.csproj,**/*.csproj}", listOf("Shop.csproj", "Shop/Shop.csproj", "src/Shop.Tests/Shop.Tests.csproj")),
                Entry("Directory.Build.props", listOf("Directory.Build.props")),
                Entry("Directory.Build.targets", listOf("Directory.Build.targets")),
                Entry("Directory.Packages.props", listOf("Directory.Packages.props")),
                Entry("{packages.lock.json,**/packages.lock.json}", listOf("packages.lock.json", "Shop/packages.lock.json")),
                Entry("global.json", listOf("global.json")),
                Entry(".config/dotnet-tools.json", listOf(".config/dotnet-tools.json")),
            ),
        )

        @JvmStatic
        fun samples() = EXPECTED.flatMap { (id, entries) ->
            entries.flatMap { entry -> entry.samples.map { org.junit.jupiter.params.provider.Arguments.of(id, entry.glob, it) } }
        }
    }
}
