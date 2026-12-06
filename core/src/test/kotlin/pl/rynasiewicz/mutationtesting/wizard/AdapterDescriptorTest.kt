package pl.rynasiewicz.mutationtesting.wizard

import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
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
          "extract": { "include": ["bin/**"], "exclude": ["bin/tmp/**"], "buildOutput": ["**/obj/**", "build/**"] },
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
    fun `the single-mutant and exclusive-run template keys are accepted as booleans and rejected otherwise`() {
        for (key in listOf("mutantRunMutatesInPlace", "exclusiveRun")) {
            val ok = valid().also { (it["workspace"]["adapter"] as ObjectNode).put(key, true) }
            assertTrue(AdapterDescriptors.parse(ok) is DescriptorLoad.Ok, key)
            val bad = valid().also { (it["workspace"]["adapter"] as ObjectNode).put(key, "yes") }
            assertTrue(errors(bad).any { key in it.message || "boolean" in it.message }, errors(bad).toString())
        }
    }

    @Test
    fun `the descriptor accepts the four marker dialects and rejects any other`() {
        for (dialect in listOf("mutation-ignore", "pit", "stryker", "stryker-js")) {
            val ok = valid().also { (it["workspace"]["adapter"] as ObjectNode).put("ignoreMarkerDialect", dialect) }
            assertTrue(AdapterDescriptors.parse(ok) is DescriptorLoad.Ok, dialect)
        }
        val bad = valid().also { (it["workspace"]["adapter"] as ObjectNode).put("ignoreMarkerDialect", "jacoco") }
        assertTrue(errors(bad).isNotEmpty())
    }

    @Test
    fun `the descriptor accepts minAdapterVersion as a dotted version and rejects other text`() {
        val ok = valid().also { (it["workspace"]["adapter"] as ObjectNode).put("minAdapterVersion", "1.1.0") }
        assertTrue(AdapterDescriptors.parse(ok) is DescriptorLoad.Ok)
        val bad = valid().also { (it["workspace"]["adapter"] as ObjectNode).put("minAdapterVersion", "newest") }
        assertTrue(errors(bad).isNotEmpty())
    }

    @Test
    fun `only a descriptor whose adapter reads that comment sets a dialect`() {
        // pit: the listener reads inline markers. stryker-net: Stryker.NET reads its own disable comments.
        val readers = mapOf("pit-gradle" to "pit", "pit-maven" to "pit", "stryker-net" to "stryker", "strykerjs-js" to "stryker-js", "strykerjs-ts" to "stryker-js")
        AdapterDescriptors.bundled().forEach {
            assertEquals(readers[it.id], it.workspace["adapter"].path("ignoreMarkerDialect").takeUnless { n -> n.isMissingNode }?.asText(), it.id)
        }
    }

    @Test
    fun `audit without ignores is an error naming the descriptor`() {
        val tree = valid().also { (it["workspace"]["adapter"] as ObjectNode).putArray("capabilities").add("audit") }
        val message = errors(tree).single().message
        assertTrue(tree["id"].asText() in message && "audit" in message && "ignores" in message, message)
        val both = valid().also { (it["workspace"]["adapter"] as ObjectNode).putArray("capabilities").add("audit").add("ignores") }
        assertTrue(AdapterDescriptors.parse(both) is DescriptorLoad.Ok)
    }

    @Test
    fun `every shipped descriptor loads and none claims audit without ignores`() {
        AdapterDescriptors.bundled().forEach {
            val caps = it.workspace["adapter"]["capabilities"].map { c -> c.asText() }
            assertTrue("audit" !in caps || "ignores" in caps, it.id)
        }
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
        assertTrue(errors(tree).any { it.pointer == "/extract/include/1" && "build/**" in it.message }, errors(tree).toString())
    }

    @Test
    fun `an include inside nested build output is rejected`() {
        val tree = valid()
        (tree["extract"]["include"] as ArrayNode).add("src/A/obj/**")
        assertTrue(errors(tree).any { it.pointer == "/extract/include/1" }, errors(tree).toString())
    }

    @Test
    fun `a root bin folder is extractable when the descriptor does not declare it build output`() {
        val d = load(valid())
        assertEquals(listOf("**/obj/**", "build/**"), d.buildOutput)
        assertTrue(d.extracts("bin/run"))
        assertTrue(!d.extracts("bin/x/obj/a.dll"))
    }

    @Test
    fun `a descriptor without buildOutput is rejected naming it`() {
        val tree = valid()
        (tree["extract"] as ObjectNode).remove("buildOutput")
        assertTrue(errors(tree).any { "buildOutput" in it.message }, errors(tree).toString())
    }

    @Test
    fun `descriptors of one adapter with different build output conflict`() {
        val a = load(valid())
        val b = a.copy(id = "other", buildOutput = listOf("**/bin/**"))
        assertEquals(1, AdapterDescriptors.extractConflicts(listOf(a, b)).size)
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

    private fun withInstall(index: Int, install: String, satisfiedBy: Boolean = false): ObjectNode {
        val tree = valid()
        val p = tree["prerequisites"][index] as ObjectNode
        p.set<ObjectNode>("install", ConfigJson.read(install))
        if (satisfiedBy) p.put("satisfiedBy", "setup")
        return tree
    }

    private fun withSetup(tree: ObjectNode): ObjectNode {
        tree.set<ArrayNode>("verifySetup", ConfigJson.read("""[{ "command": ["sample", "fetch"] }]"""))
        return tree
    }

    private fun load(tree: ObjectNode) = (AdapterDescriptors.parse(tree) as DescriptorLoad.Ok).descriptor

    private val pubGet = """{ "docs": "https://example.org/fetch", "command": ["dart", "pub", "get", "--directory", "${'$'}{adapterDir}"],
        "windows": { "executable": "dart.bat" }, "runBy": "wizard" }"""

    @Test
    fun `a prerequisite without install loads with none`() {
        val d = load(valid())
        assertTrue(d.prerequisites.all { it.install == null && it.satisfiedBy == null })
    }

    @Test
    fun `install is parsed with its argv, docs and runBy`() {
        val install = load(withInstall(0, pubGet)).prerequisites[0].install!!
        assertEquals("https://example.org/fetch", install.docs)
        assertEquals(listOf("dart", "pub", "get", "--directory", "${'$'}{adapterDir}"), install.command)
        assertEquals(RunBy.WIZARD, install.runBy)
    }

    @Test
    fun `the Windows override swaps only argv0 and other systems use the base argv`() {
        val d = load(withInstall(0, pubGet))
        val root = java.nio.file.Path.of("ws")
        val win = d.installCommand(d.prerequisites[0], root, pl.rynasiewicz.mutationtesting.config.Os.WINDOWS)
        val linux = d.installCommand(d.prerequisites[0], root, pl.rynasiewicz.mutationtesting.config.Os.LINUX)
        assertEquals("dart.bat", win[0])
        assertEquals("dart", linux[0])
        assertEquals(win.drop(1), linux.drop(1))
    }

    @Test
    fun `adapterDir is expanded in the install argv`() {
        val d = load(withInstall(0, pubGet))
        val root = java.nio.file.Path.of("ws")
        val argv = d.installCommand(d.prerequisites[0], root, pl.rynasiewicz.mutationtesting.config.Os.LINUX)
        assertEquals(DescriptorTemplate(d, root).text("\${adapterDir}"), argv.last())
    }

    @Test
    fun `install and satisfiedBy are parsed on tool, file and buildFileContains`() {
        var tree = valid()
        for (i in 0..2) {
            val p = tree["prerequisites"][i] as ObjectNode
            p.set<ObjectNode>("install", ConfigJson.read("""{ "docs": "https://example.org/$i", "runBy": "user" }"""))
            p.put("satisfiedBy", "setup")
        }
        tree = withSetup(tree)
        val prerequisites = load(tree).prerequisites
        assertEquals(listOf("https://example.org/0", "https://example.org/1", "https://example.org/2"), prerequisites.map { it.install?.docs })
        assertTrue(prerequisites.all { it.install?.runBy == RunBy.USER && it.satisfiedBy == SatisfiedBy.SETUP })
    }

    @Test
    fun `an unknown variable in install command is rejected at its argv index`() {
        val tree = withInstall(1, """{ "command": ["fetch", "${'$'}{nope}"], "runBy": "user" }""")
        assertEquals(listOf("/prerequisites/1/install/command/1"), errors(tree).map { it.pointer })
    }

    @Test
    fun `an unknown variable in install docs is rejected`() {
        val tree = withInstall(1, """{ "docs": "https://example.org/${'$'}{nope}", "runBy": "user" }""")
        assertEquals(listOf("/prerequisites/1/install/docs"), errors(tree).map { it.pointer })
    }

    @Test
    fun `an escaped dollar in install command stays literal`() {
        val d = load(withInstall(1, """{ "command": ["echo", "${'$'}${'$'}{HOME}"], "runBy": "user" }"""))
        val argv = d.installCommand(d.prerequisites[1], java.nio.file.Path.of("ws"), pl.rynasiewicz.mutationtesting.config.Os.LINUX)
        assertEquals("${'$'}{HOME}", argv[1])
    }

    @Test
    fun `satisfiedBy setup without verifySetup is rejected`() {
        val tree = valid()
        (tree["prerequisites"][1] as ObjectNode).put("satisfiedBy", "setup")
        assertEquals(listOf("/prerequisites/1/satisfiedBy"), errors(tree).map { it.pointer })
    }

    @Test
    fun `an unknown runBy is rejected by the schema`() {
        assertTrue(errors(withInstall(0, """{ "command": ["x"], "runBy": "admin" }""")).isNotEmpty())
    }

    @Test
    fun `a non-https docs link is rejected`() {
        assertTrue(errors(withInstall(0, """{ "docs": "http://example.org", "runBy": "user" }""")).isNotEmpty())
    }

    @Test
    fun `a satisfiedBy other than setup is rejected`() {
        val tree = withSetup(valid())
        (tree["prerequisites"][1] as ObjectNode).put("satisfiedBy", "user")
        assertTrue(errors(tree).isNotEmpty())
    }

    @Test
    fun `every bundled descriptor still validates and loads`() {
        val ids = AdapterDescriptors.bundled().map { it.id }
        assertTrue(ids.containsAll(listOf("dart_mutant", "pit-gradle", "pit-maven")), ids.toString())
    }

    private fun withMarkers(vararg markers: String) = valid().apply {
        putArray("markers").apply { markers.forEach { add(it) } }
    }

    @Test
    fun `a marker glob loads`() {
        assertEquals(listOf("*.sln"), load(withMarkers("*.sln")).markers)
    }

    @Test
    fun `a marker with a path separator is rejected`() {
        assertTrue(errors(withMarkers("src/*.sln")).isNotEmpty())
    }

    @Test
    fun `a marker glob detects a matching file but not one with a longer extension`(@TempDir dir: Path) {
        val d = load(withMarkers("*.sln"))
        val a = Files.createDirectories(dir.resolve("a"))
        Files.writeString(a.resolve("Foo.sln"), "")
        val b = Files.createDirectories(dir.resolve("b"))
        Files.writeString(b.resolve("Foo.sln.bak"), "")
        assertEquals(Detection.Match, d.detect(a))
        assertEquals(Detection.NoMarker, d.detect(b))
    }

    @Test
    fun `a marker glob does not match a directory`(@TempDir dir: Path) {
        Files.createDirectories(dir.resolve("Foo.sln"))
        assertEquals(Detection.NoMarker, load(withMarkers("*.sln")).detect(dir))
    }

    @Test
    fun `an exact marker matches only its own name`(@TempDir dir: Path) {
        val d = load(withMarkers("build.sample"))
        assertEquals(Detection.NoMarker, d.detect(dir))
        Files.writeString(dir.resolve("xbuild.sample"), "")
        assertEquals(Detection.NoMarker, d.detect(dir))
        Files.writeString(dir.resolve("build.sample"), "")
        assertEquals(Detection.Match, d.detect(dir))
    }

    private fun installFor(id: String, dir: Path, vararg lockfiles: String): List<String> {
        lockfiles.forEach { Files.writeString(dir.resolve(it), "") }
        val d = AdapterDescriptors.bundled().single { it.id == id }
        return d.verifySetup(dir, pl.rynasiewicz.mutationtesting.config.Os.LINUX).map { it.take(2).joinToString(" ") }
    }

    @Test
    fun `StrykerJS verification installs with the package manager of the lockfile`(@TempDir dir: Path) {
        for (id in listOf("strykerjs-js", "strykerjs-ts")) {
            assertEquals(listOf("npm install"), installFor(id, dir), id)
        }
        assertEquals(listOf("yarn install"), installFor("strykerjs-ts", dir, "yarn.lock"))
        assertEquals(listOf("pnpm install"), installFor("strykerjs-ts", dir, "pnpm-lock.yaml"))
        assertEquals(listOf("npm install"), installFor("strykerjs-js", dir.resolveSibling(dir.fileName.toString() + "x").also { Files.createDirectories(it) }, "package-lock.json"))
    }

    @Test
    fun `whenFiles needs one file and unlessFiles skips on any`(@TempDir dir: Path) {
        val c = SetupCommand(listOf("x"), null, listOf("a", "b"), listOf("c"))
        assertTrue(!c.applies(dir))
        Files.writeString(dir.resolve("b"), "")
        assertTrue(c.applies(dir))
        Files.writeString(dir.resolve("c"), "")
        assertTrue(!c.applies(dir))
        assertTrue(SetupCommand(listOf("x"), null).applies(dir))
    }
}
