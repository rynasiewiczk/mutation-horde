package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.config.ConfigJson

class AdapterDescriptorTest {
    private fun valid(): ObjectNode = ConfigJson.read(
        """
        {
          "descriptorVersion": 1,
          "id": "sample",
          "displayName": "Sample tool",
          "adapter": "sample",
          "markers": ["build.sample"],
          "extract": { "include": ["bin/**"], "exclude": ["bin/tmp/**"] },
          "prerequisites": [
            { "id": "tool", "kind": "tool", "description": "The sample tool", "command": ["sample", "--version"],
              "versionPattern": "(\\d+\\.\\d+)", "minVersion": "1.2", "hint": "install sample" },
            { "id": "deps", "kind": "file", "description": "Adapter dependencies", "path": "${'$'}{adapterDir}/deps.lock",
              "hint": "cd ${'$'}{adapterDir} && sample fetch" },
            { "id": "plugin", "kind": "buildFileContains", "description": "Listener in the build", "files": ["build.sample"],
              "pattern": "listener", "hint": "add: listener" }
          ],
          "questions": [
            { "id": "module", "type": "text", "label": "Module name", "default": "main" },
            { "id": "flavour", "type": "choice", "label": "Flavour", "choices": ["a", "b"], "default": "a" }
          ],
          "workspace": {
            "sources": { "include": ["src/**/*.s"] },
            "tests": { "include": ["test/**/*_test.s"], "preset": "dart" },
            "adapter": {
              "run": ["sample", "${'$'}{adapterDir}/bin/run", "--module", "${'$'}{answer:module}", "--target", "${'$'}{target}", "--home", "${'$'}{env:HOME}"],
              "events": "file",
              "mutatesInPlace": false,
              "capabilities": ["fileTarget"]
            }
          }
        }
        """,
    ) as ObjectNode

    private fun errors(tree: ObjectNode) = (AdapterDescriptors.parse(tree) as DescriptorLoad.Invalid).errors

    @Test
    fun `a valid descriptor loads`() {
        val loaded = AdapterDescriptors.parse(valid())
        assertTrue(loaded is DescriptorLoad.Ok, loaded.toString())
        val descriptor = (loaded as DescriptorLoad.Ok).descriptor
        assertEquals("sample", descriptor.id)
        assertEquals("sample", descriptor.adapter)
        assertEquals(listOf("build.sample"), descriptor.markers)
        assertEquals(listOf("tool", "deps", "plugin"), descriptor.prerequisites.map { it.id })
        assertEquals(listOf("module", "flavour"), descriptor.questions.map { it.id })
        assertEquals(false, descriptor.workspace["adapter"]["mutatesInPlace"].asBoolean())
    }

    private fun descriptor(id: String, adapter: String, include: List<String>, exclude: List<String> = emptyList()) =
        (AdapterDescriptors.parse(valid()) as DescriptorLoad.Ok).descriptor
            .copy(id = id, adapter = adapter, extractInclude = include, extractExclude = exclude)

    @Test
    fun `descriptors sharing an adapter with different extract sets conflict, naming both`() {
        val conflicts = AdapterDescriptors.extractConflicts(
            listOf(descriptor("tool-a", "tool", listOf("listener/**")), descriptor("tool-b", "tool", listOf("listener/**", "presets/**"))),
        )
        assertEquals(1, conflicts.size, conflicts.toString())
        assertTrue("tool-a" in conflicts.single() && "tool-b" in conflicts.single(), conflicts.single())
    }

    @Test
    fun `equal extract sets in any order, or different adapters, do not conflict`() {
        val conflicts = AdapterDescriptors.extractConflicts(
            listOf(
                descriptor("tool-a", "tool", listOf("a/**", "b/**")),
                descriptor("tool-b", "tool", listOf("b/**", "a/**")),
                descriptor("other", "other", listOf("c/**")),
            ),
        )
        assertEquals(emptyList<String>(), conflicts)
        val excludeDiffers = AdapterDescriptors.extractConflicts(
            listOf(descriptor("tool-a", "tool", listOf("a/**")), descriptor("tool-b", "tool", listOf("a/**"), listOf("a/x/**"))),
        )
        assertEquals(1, excludeDiffers.size)
    }

    @Test
    fun `the bundled descriptors have one extract set per adapter`() {
        assertEquals(emptyList<String>(), AdapterDescriptors.extractConflicts(AdapterDescriptors.bundled()))
    }

    @Test
    fun `a missing required field is an error naming it`() {
        val tree = valid().apply { remove("markers") }
        assertTrue(errors(tree).any { "markers" in it.message }, errors(tree).toString())
    }

    @Test
    fun `a missing required template field is an error naming it`() {
        val tree = valid()
        (tree["workspace"]["adapter"] as ObjectNode).remove("mutatesInPlace")
        assertTrue(errors(tree).any { "mutatesInPlace" in it.message }, errors(tree).toString())
    }

    @Test
    fun `a default timeout without a mutantTimeout claim is rejected, since no adapter would enforce it`() {
        val tree = valid().apply { (this["workspace"] as ObjectNode).putObject("defaults").put("timeout", 60) }
        assertTrue(errors(tree).any { "timeout" in it.message }, errors(tree).toString())
    }

    @Test
    fun `defaults may be absent when the adapter enforces no per-mutant timeout`() {
        val tree = valid().apply { (this["workspace"] as ObjectNode).remove("defaults") }
        assertTrue(AdapterDescriptors.parse(tree) is DescriptorLoad.Ok)
    }

    @Test
    fun `an adapter claiming mutantTimeout must carry a default timeout`() {
        val tree = valid()
        val workspace = tree["workspace"] as ObjectNode
        (workspace["adapter"]["capabilities"] as ArrayNode).add("mutantTimeout")
        workspace.remove("defaults")
        assertTrue(errors(tree).any { "defaults" in it.message }, errors(tree).toString())
        workspace.putObject("defaults")
        assertTrue(errors(tree).any { "timeout" in it.message }, errors(tree).toString())
    }

    @Test
    fun `an unknown question type is rejected`() {
        val tree = valid()
        ((tree["questions"] as ArrayNode)[0] as ObjectNode).put("type", "slider")
        assertTrue(errors(tree).any { it.pointer == "/questions/0/type" }, errors(tree).toString())
    }

    @Test
    fun `a template argv with an unknown variable is rejected`() {
        val tree = valid()
        (tree["workspace"]["adapter"]["run"] as ArrayNode).add("${'$'}{nope}")
        val found = errors(tree)
        assertTrue(found.any { it.pointer == "/workspace/adapter/run/8" && "nope" in it.message }, found.toString())
    }

    @Test
    fun `an answer variable must name a declared question`() {
        val tree = valid()
        (tree["workspace"]["adapter"]["run"] as ArrayNode).set(3, TextNode("${'$'}{answer:missing}"))
        assertTrue(errors(tree).any { "answer:missing" in it.message }, errors(tree).toString())
    }

    @Test
    fun `an extract pattern reaching into build output is rejected`() {
        val tree = valid()
        (tree["extract"]["include"] as ArrayNode).add("build/**")
        assertTrue(errors(tree).any { it.pointer.startsWith("/extract/include") }, errors(tree).toString())
    }

    @Test
    fun `malformed JSON text is an error, not an exception`() {
        val loaded = AdapterDescriptors.parse("{ nope")
        assertTrue(loaded is DescriptorLoad.Invalid)
    }

    @Test
    fun `a skip rule loads`() {
        val tree = valid()
        tree.putArray("skip").addObject().apply {
            putArray("files").add("build.sample")
            put("pattern", "android")
            put("reason", "Android projects are not supported")
        }
        val descriptor = (AdapterDescriptors.parse(tree) as DescriptorLoad.Ok).descriptor
        assertEquals(listOf(SkipRule(listOf("build.sample"), "android", "Android projects are not supported")), descriptor.skip)
    }

    @Test
    fun `a skip rule without a reason is rejected`() {
        val tree = valid()
        tree.putArray("skip").addObject().apply {
            putArray("files").add("build.sample")
            put("pattern", "android")
        }
        assertTrue(errors(tree).any { "reason" in it.message }, errors(tree).toString())
    }

    @Test
    fun `a versionPattern without a capture group is rejected naming it`() {
        val tree = valid().apply { (this["prerequisites"][0] as ObjectNode).put("versionPattern", """\d+\.\d+""") }
        assertTrue(errors(tree).any { it.pointer == "/prerequisites/0/versionPattern" && "group" in it.message }, errors(tree).toString())
    }

    @Test
    fun `a versionPattern that is not a regular expression is rejected naming it`() {
        val tree = valid().apply { (this["prerequisites"][0] as ObjectNode).put("versionPattern", """(\d+""") }
        assertTrue(errors(tree).any { it.pointer == "/prerequisites/0/versionPattern" }, errors(tree).toString())
    }

    @Test
    fun `every bundled tool prerequisite has a versionPattern with a capture group`() {
        for (d in AdapterDescriptors.bundled()) for (p in d.prerequisites.filterIsInstance<Prerequisite.Tool>()) {
            assertTrue(Regex(p.versionPattern).toPattern().matcher("").groupCount() >= 1, "${d.id}/${p.id}")
        }
    }

    @Test
    fun `a tool prerequisite may carry its own timeout`() {
        val tree = valid().apply { (this["prerequisites"][0] as ObjectNode).put("timeoutSeconds", 90) }
        val tool = (AdapterDescriptors.parse(tree) as DescriptorLoad.Ok).descriptor.prerequisites[0] as Prerequisite.Tool
        assertEquals(java.time.Duration.ofSeconds(90), tool.timeout)
    }

    @Test
    fun `the bundled flutter probe allows a cold flutter --version 90 s`() {
        val flutter = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }
            .prerequisites.single { it.id == "flutter" } as Prerequisite.Tool
        assertEquals(java.time.Duration.ofSeconds(90), flutter.timeout)
    }

    @Test
    fun `a zero timeoutSeconds is rejected naming it`() {
        val tree = valid().apply { (this["prerequisites"][0] as ObjectNode).put("timeoutSeconds", 0) }
        assertTrue(errors(tree).any { it.pointer == "/prerequisites/0/timeoutSeconds" }, errors(tree).toString())
    }
}
