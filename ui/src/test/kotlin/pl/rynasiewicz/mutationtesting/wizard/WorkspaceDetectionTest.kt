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
}
