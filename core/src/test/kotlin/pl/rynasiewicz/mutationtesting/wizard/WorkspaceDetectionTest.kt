package pl.rynasiewicz.mutationtesting.wizard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class WorkspaceDetectionTest {
    @TempDir
    lateinit var project: Path

    private val descriptors = AdapterDescriptors.bundled()

    private fun file(path: String, text: String = "") {
        val target = project.resolve(path)
        Files.createDirectories(target.parent)
        Files.writeString(target, text)
    }

    private fun detect(mainRoot: String? = null) =
        WorkspaceDetection.detect(project, descriptors, mainRoot?.let(project::resolve))

    @Test
    fun `a single pubspec proposes one dart_mutant workspace`() {
        file("pubspec.yaml", "name: app\n")

        val detected = detect(mainRoot = "")

        assertEquals(listOf("dart_mutant" to "."), detected.proposals.map { it.descriptor.id to it.root })
        assertTrue(detected.proposals.single().checked)
        assertEquals(emptyList<WorkspaceDetection.Fallback>(), detected.fallbacks)
    }

    @Test
    fun `dependency folders are never searched`() {
        file("pubspec.yaml", "name: app\n")
        file("node_modules/pkg/pom.xml", "<project/>\n")
        file("node_modules/.pnpm/x@1/node_modules/y/package.json", "{}\n")

        val detected = detect(mainRoot = "")

        assertEquals(listOf("."), detected.proposals.map { it.root })
        assertEquals(emptyList<String>(), detected.skipped.map { it.root })
    }

    @Test
    fun `Gradle and Maven markers propose their presets`() {
        file("svc-gradle/build.gradle.kts", "plugins { java }\n")
        file("svc-groovy/build.gradle", "apply plugin: 'java'\n")
        file("svc-maven/pom.xml", "<project/>\n")

        val byRoot = detect().proposals.associate { it.root to it.descriptor.id }

        assertEquals(mapOf("svc-gradle" to "pit-gradle", "svc-groovy" to "pit-gradle", "svc-maven" to "pit-maven"), byRoot)
    }

    @Test
    fun `build, dart_tool and extracted adapter folders are not searched`() {
        file("build/pubspec.yaml")
        file("pkg/build/pubspec.yaml")
        file(".dart_tool/pkg/pubspec.yaml")
        file(".mutation/adapters/dart_mutant/pubspec.yaml")

        val detected = detect()

        assertEquals(emptyList<WorkspaceProposal>(), detected.proposals)
    }

    @Test
    fun `a monorepo proposes every marker root and checks only the main one`() {
        file("pubspec.yaml")
        file("packages/core/pubspec.yaml")
        file("server/pom.xml", "<project/>\n")

        val proposals = detect(mainRoot = "packages/core").proposals

        assertEquals(setOf(".", "packages/core", "server"), proposals.map { it.root }.toSet())
        assertEquals(listOf("packages/core"), proposals.filter { it.checked }.map { it.root })
    }

    @Test
    fun `proposal names are unique`() {
        file("a/core/pubspec.yaml")
        file("b/core/pubspec.yaml")

        val names = detect().proposals.map { it.name }

        assertEquals(names.distinct(), names)
    }

    @Test
    fun `the project root keeps its folder name when a nested root shares that name`() {
        val folder = project.fileName.toString()
        file("pubspec.yaml")
        file("$folder/pubspec.yaml")
        val names = detect().proposals.associate { it.root to it.name }

        assertTrue(names.getValue(".").startsWith(folder), "$names")
        assertEquals(2, names.values.toSet().size, "$names")
        assertTrue(names.values.none { it.startsWith(".") }, "$names")
    }

    @Test
    fun `nested overlapping roots are rejected naming both`() {
        file("pubspec.yaml")
        file("packages/core/pubspec.yaml")
        val proposals = detect().proposals

        val errors = WorkspaceDetection.overlaps(proposals.map { it.selected() }).errors

        assertEquals(1, errors.size)
        val outer = proposals.single { it.root == "." }
        val inner = proposals.single { it.root == "packages/core" }
        assertTrue(errors.single().contains(outer.name) && errors.single().contains(inner.name), errors.single())
        assertTrue(errors.single().contains("packages/core"), errors.single())
    }

    @Test
    fun `sibling roots sharing a name prefix do not overlap`() {
        file("app/pubspec.yaml")
        file("app2/pubspec.yaml")

        assertEquals(emptyList<String>(), WorkspaceDetection.overlaps(detect().proposals.map { it.selected() }).errors)
    }

    private fun WorkspaceProposal.selected() = WorkspaceDetection.Selected(name, root, descriptor)

    private fun descriptor(id: String) = descriptors.single { it.id == id }

    @Test
    fun `a Dart root nested in a C# root is allowed with a note`() {
        val result = WorkspaceDetection.overlaps(
            listOf(
                WorkspaceDetection.Selected("CalenDiary", ".", descriptor("stryker-net")),
                WorkspaceDetection.Selected("FlutterApp", "Clients/FlutterApp", descriptor("dart_mutant")),
            ),
        )

        assertEquals(emptyList<String>(), result.errors)
        assertEquals(1, result.notes.size)
        assertTrue(result.notes.single().contains("FlutterApp") && result.notes.single().contains("CalenDiary"), result.notes.single())
    }

    @Test
    fun `nested roots of adapters sharing a file extension are rejected`() {
        val result = WorkspaceDetection.overlaps(
            listOf(
                WorkspaceDetection.Selected("outer", ".", descriptor("pit-maven")),
                WorkspaceDetection.Selected("inner", "svc", descriptor("pit-gradle")),
            ),
        )

        assertEquals(listOf("Workspaces outer (.) and inner (svc) have overlapping roots"), result.errors)
    }

    @Test
    fun `a custom adapter nested with any adapter is rejected`() {
        val result = WorkspaceDetection.overlaps(
            listOf(
                WorkspaceDetection.Selected("outer", ".", null),
                WorkspaceDetection.Selected("app", "app", descriptor("dart_mutant")),
            ),
        )

        assertEquals(1, result.errors.size)
        assertEquals(emptyList<String>(), result.notes)
    }

    @Test
    fun `no marker yields no proposal and offers manual and custom`() {
        file("README.md", "nothing to build\n")

        val detected = detect(mainRoot = "")

        assertEquals(emptyList<WorkspaceProposal>(), detected.proposals)
        assertEquals(listOf(WorkspaceDetection.Fallback.MANUAL, WorkspaceDetection.Fallback.CUSTOM), detected.fallbacks)
    }

    @Test
    fun `a skipped marker is reported with its reason, not proposed`() {
        file("android/build.gradle.kts", "plugins { id(\"com.android.application\") }\n")

        val detected = detect()

        assertEquals(emptyList<WorkspaceProposal>(), detected.proposals)
        assertEquals(listOf("android"), detected.skipped.map { it.root })
        assertTrue(detected.skipped.single().reason.isNotBlank())
    }

    @Test
    fun `two descriptors marking one root get names suffixed with their descriptor ids`() {
        file("svc/build.gradle.kts")
        file("svc/pom.xml")

        val proposals = detect().proposals.filter { it.root == "svc" }

        assertEquals(setOf("svc-pit-gradle", "svc-pit-maven"), proposals.map { it.name }.toSet())
    }

    @Test
    fun `the empty state names every bundled descriptor's workspace markers`() {
        val text = WorkspaceDetection.emptyStateText(descriptors)

        listOf("pubspec.yaml", "*.sln", "build.gradle.kts", "build.gradle", "pom.xml").forEach { assertTrue(it in text, "$it missing from: $text") }
    }

    @Test
    fun `the empty state follows the descriptors, not a fixed list`() {
        val fake = descriptors.first().copy(id = "fake", markers = listOf("fake.marker"))

        val text = WorkspaceDetection.emptyStateText(listOf(fake))

        assertTrue("fake.marker" in text, text)
        assertTrue("pubspec.yaml" !in text, text)
    }

    @Test
    fun `a skip reason reads as a sentence naming the folder, not a reason id`() {
        val d = descriptors.first { it.id == "pit-maven" }
        val rule = d.skip.first()

        val sentence = WorkspaceDetection.skipSentence(SkippedRoot("svc", d, rule.reason))

        assertTrue(sentence.startsWith("svc was not proposed"), sentence)
        assertTrue(rule.reason in sentence, sentence)
        assertTrue(sentence.endsWith("."), sentence)
    }

    @Test
    fun `every bundled skip reason becomes a sentence ending in one full stop`() {
        descriptors.flatMap { d -> d.skip.map { d to it.reason } }.forEach { (d, reason) ->
            val sentence = WorkspaceDetection.skipSentence(SkippedRoot(".", d, reason))
            assertTrue(sentence.endsWith(".") && !sentence.endsWith(".."), sentence)
            assertTrue(sentence.first().isUpperCase() || sentence.startsWith("."), sentence)
        }
    }

    @Test
    fun `the selection column header is Include`() {
        assertEquals("Include", WorkspaceDetection.INCLUDE_COLUMN)
    }
}
