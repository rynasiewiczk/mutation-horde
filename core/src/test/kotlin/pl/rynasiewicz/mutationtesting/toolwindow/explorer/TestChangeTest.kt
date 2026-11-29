package pl.rynasiewicz.mutationtesting.toolwindow.explorer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TestChangeTest {
    private val recorded = setOf("test/a_test.dart", "test/b_test.dart")
    private val manifests = setOf("pubspec.yaml")

    private fun of(vararg changed: String) = TestChange.of(changed.toList(), recorded, manifests)

    @Test
    fun `only new test paths are added`() = assertEquals(TestChange.ADDED, of("test/new_test.dart", "test/other_test.dart"))

    @Test
    fun `a modified test is changed`() = assertEquals(TestChange.CHANGED, of("test/a_test.dart"))

    @Test
    fun `a removed test is changed`() = assertEquals(TestChange.CHANGED, of("test/b_test.dart"))

    @Test
    fun `a changed manifest is changed`() = assertEquals(TestChange.CHANGED, of("pubspec.yaml"))

    @Test
    fun `added and modified tests together are changed`() = assertEquals(TestChange.CHANGED, of("test/a_test.dart", "test/new_test.dart"))

    @Test
    fun `no changed paths is changed`() = assertEquals(TestChange.CHANGED, of())
}
