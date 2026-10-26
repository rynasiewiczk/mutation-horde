package pl.rynasiewicz.mutationtesting.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TreeJsonTest {
    private val json = """
        {
          "path": "lib",
          "tests": {"nested": ["test/a_test.dart", "test/b_test.dart"], "own": ["test/a_test.dart"]},
          "lastRun": null,
          "children": [
            {
              "path": "lib/comparison",
              "tests": {"nested": ["test/b_test.dart"], "own": ["test/b_test.dart"]},
              "lastRun": {
                "date": "2026-10-20T14:05:00.000Z",
                "nested": true, "commit": "abc1234", "dirty": false,
                "tests": 1, "mutants": 10, "killed": 7, "survived": 2, "timeout": 1, "errors": 0,
                "score": 80, "extraArgs": "--sample 5", "sampled": true, "failed": false,
                "outcome": "ok", "report": "20261020T140500Z_lib_comparison.json",
                "futureField": 42,
                "survivors": [
                  {"file": "lib/comparison/x.dart", "line": 12, "column": 3,
                   "mutator": "ArithmeticOperator", "replacement": "-", "description": "+ to -"}
                ]
              },
              "children": []
            }
          ]
        }
    """.trimIndent()

    private fun ok(text: String) = (parseTree(text) as TreeLoad.Loaded).root

    @Test
    fun `files are leaf nodes whose tests are both nested and own`() {
        val root = ok(
            """
            {"path": "lib", "tests": {"nested": [], "own": []}, "lastRun": null, "children": [],
             "files": [{"path": "lib/x.dart", "tests": ["test/x_test.dart"], "lastRun": null}]}
            """.trimIndent(),
        )
        val file = root.files.single()
        assertEquals("lib/x.dart", file.path)
        assertTrue(file.isFile)
        assertEquals(listOf("test/x_test.dart"), file.nestedTests)
        assertEquals(file.nestedTests, file.ownTests)
        assertNull(file.lastRun)
    }

    @Test
    fun `output without files still loads`() {
        assertTrue(ok(json).files.isEmpty())
        assertTrue(!ok(json).isFile)
    }

    @Test
    fun `folders and their tests`() {
        val root = ok(json)
        assertEquals("lib", root.path)
        assertEquals(listOf("test/a_test.dart", "test/b_test.dart"), root.nestedTests)
        assertEquals(listOf("test/a_test.dart"), root.ownTests)
        assertEquals(listOf("lib/comparison"), root.children.map { it.path })
    }

    @Test
    fun `last run with survivors`() {
        val run = ok(json).children.single().lastRun!!
        assertEquals("2026-10-20T14:05:00Z", run.date.toString())
        assertEquals(80, run.score)
        assertEquals(7, run.killed)
        assertEquals(2, run.survived)
        assertTrue(run.sampled)
        assertTrue(run.nested)
        assertEquals(false, run.failed)
        assertEquals(
            listOf(Survivor("lib/comparison/x.dart", 12, 3, "ArithmeticOperator", "-", "+ to -")),
            run.survivors,
        )
    }

    @Test
    fun `missing last run is null`() {
        assertNull(ok(json).lastRun)
        assertNull(ok("""{"path":"lib","tests":{"nested":[],"own":[]},"children":[]}""").lastRun)
    }

    @Test
    fun `null score stays null`() {
        val text = json.replace("\"score\": 80", "\"score\": null")
        assertNull(ok(text).children.single().lastRun!!.score)
    }

    @Test
    fun `unknown fields are ignored`() {
        assertEquals("lib", ok("""{"path":"lib","extra":{"a":1},"tests":{"nested":[],"own":[]},"children":[]}""").path)
    }

    @Test
    fun `malformed json is an error`() {
        assertTrue(parseTree("{not json") is TreeLoad.Failed)
        assertTrue(parseTree("") is TreeLoad.Failed)
        assertTrue(parseTree("[]") is TreeLoad.Failed)
        assertTrue(parseTree("""{"tests":{}}""") is TreeLoad.Failed)
    }
}
