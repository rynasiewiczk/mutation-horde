package pl.rynasiewicz.mutationtesting.release

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import pl.rynasiewicz.mutationtesting.wizard.AdapterDescriptors
import pl.rynasiewicz.mutationtesting.wizard.Prerequisite
import java.nio.file.Files
import java.nio.file.Path

/**
 * The release rules the workflows must keep (release spec 8-17), read from the workflow files as text: a job is the
 * block under `jobs:` that starts at a two-space-indented `<id>:` line, its comment lines left out.
 */
class ReleaseWorkflowTest {
    private val root = Path.of("..")
    private fun text(path: String) = Files.readString(root.resolve(path)).replace("\r\n", "\n")
    private val ci = text(".github/workflows/ci.yml")
    private val release = text(".github/workflows/release.yml")

    private fun jobs(workflow: String): Map<String, String> {
        val body = workflow.substringAfter("\njobs:\n")
        val starts = Regex("""(?m)^  ([A-Za-z0-9_-]+):\s*$""").findAll(body).toList()
        return starts.mapIndexed { i, m ->
            val block = body.substring(m.range.first, starts.getOrNull(i + 1)?.range?.first ?: body.length)
            m.groupValues[1] to block.lines().filterNot { it.trimStart().startsWith("#") }.joinToString("\n")
        }.toMap()
    }

    private fun matrixIdes(job: String) = Regex("""(?m)^\s+- ([A-Z]{2}-[0-9][0-9.]*)\s*$""").findAll(job).map { it.groupValues[1] }.toList() +
        Regex("""ide: \[([^]]+)]""").findAll(job).flatMap { it.groupValues[1].split(',').map(String::trim) }.toList()

    @Test
    fun `the dart_mutant SHA-256 values in the workflows are the descriptor's`() {
        val hint = AdapterDescriptors.bundled().single { it.id == "dart_mutant" }.prerequisites
            .filterIsInstance<Prerequisite.Tool>().single { it.id == "dartMutant" }.hint
        for (workflow in listOf(ci, release)) {
            val pinned = Regex("""DART_MUTANT_SHA256_[A-Z0-9_]+: ([0-9a-f]{64})""").findAll(workflow).map { it.groupValues[1] }.toList()
            assertEquals(3, pinned.size, pinned.toString())
            pinned.forEach { assertTrue(it in hint, "$it is not in the dart_mutant descriptor") }
            assertTrue("DART_MUTANT_VERSION: \"0.5.1\"" in workflow)
        }
    }

    @Test
    fun `every Verifier IDE is pinned, one per job, never recommended`() {
        for ((workflow, job, least) in listOf(Triple(ci, "verifier", 4), Triple(release, "verifier", 22))) {
            val ides = matrixIdes(jobs(workflow).getValue(job))
            assertTrue(ides.size >= least, ides.toString())
            ides.forEach { assertTrue(Regex("""[A-Z]{2}-\d{3,4}(\.\d+)+""").matches(it), "not a pinned IDE: $it") }
            assertTrue("recommended" !in workflow && "select {" !in workflow)
        }
        val release = matrixIdes(jobs(release).getValue("verifier")).map { it.substringBefore('-') }.toSet()
        assertEquals(setOf("IU", "PY", "WS", "PS", "GO", "CL", "RD", "RM", "DB", "RR", "AI"), release)
    }

    @Test
    fun `only the publish job has the release environment and the secrets, and it needs every gate`() {
        val jobs = jobs(release)
        val publish = jobs.getValue("publish")
        jobs.filterKeys { it != "publish" }.forEach { (id, job) ->
            assertTrue("secrets." !in job && "environment:" !in job, "$id reads secrets or an environment")
        }
        assertTrue("environment: release" in publish)
        for (secret in listOf("CERTIFICATE_CHAIN", "PRIVATE_KEY", "PRIVATE_KEY_PASSWORD", "PUBLISH_TOKEN")) {
            assertTrue("secrets.$secret" in publish, secret)
        }
        val needs = Regex("""needs: \[([^]]+)]""").find(publish)!!.groupValues[1].split(',').map(String::trim).toSet()
        assertTrue(needs.containsAll(setOf("build", "test", "verifier", "verifier-phpstorm-263", "contract", "listener")), needs.toString())
        assertTrue("./gradlew test" in jobs.getValue("test"), "the release reruns the fast tier on the tagged commit")
        assertTrue("if: needs.info.outputs.dry_run == 'false'" in publish, "a dry run never publishes")
        assertTrue("secrets." !in ci, "the PR workflow uses no secrets")
    }

    @Test
    fun `the dry run and the publish job sign, verify and check the upload of the same -PpluginZip`() {
        val jobs = jobs(release)
        for (id in listOf("signing-dry-run", "publish")) {
            val sign = jobs.getValue(id).lines().single { ":ui:signPlugin" in it }
            assertTrue(":ui:verifyPluginSignature :ui:checkPublishArchive" in sign, "$id: $sign")
            assertTrue("-PpluginZip=" in jobs.getValue(id), id)
        }
        val upload = jobs.getValue("publish").lines().single { ":ui:publishPlugin" in it }
        assertTrue("-PpluginZip=" in upload, upload)
        val ui = text("ui/build.gradle.kts")
        assertTrue("tasks.publishPlugin { archiveFiles.setFrom(signed) }" in ui && "inputArchiveFile = signed" in ui)
        assertTrue("needs: info" in jobs.getValue("tools"), "the release matrix starts only for a valid tag")
    }

    @Test
    fun `every Stryker_NET cell runs on SDK 10 alone, as the net10_0 adapter needs`() {
        val action = text(".github/actions/contract-tools/action.yml")
        assertTrue(Regex("""(?s)dotnet-version:.*?default: 10\.0\.x\n""").containsMatchIn(action), "contract-tools installs SDK 10 only")
        for (workflow in listOf(".github/workflows/ci.yml", ".github/workflows/release.yml", ".github/workflows/weekly.yml")) {
            assertTrue("dotnet-version:" !in text(workflow), "$workflow overrides the contract-tools SDKs")
        }
        val adapter = text("adapters/stryker_net/src/StrykerNetAdapter/StrykerNetAdapter.csproj")
        assertTrue("<TargetFramework>net10.0</TargetFramework>" in adapter, "the adapter targets net10.0")
    }

    @Test
    fun `the nightly link check is first-party and never gates`() {
        val links = text(".github/workflows/links.yml")
        val actions = Regex("""uses: (\S+)""").findAll(links).map { it.groupValues[1] }.toList()
        assertEquals(listOf("actions/checkout@v4"), actions, "the link check adds no third-party action")
        assertTrue(".github/scripts/check_links.py" in links && "continue-on-error: true" in links)
        assertTrue("links.yml" !in release && "check_links" !in release, "the release never waits for the link check")
    }

    @Test
    fun `the PhpStorm 263 exemption lists exactly the five SM classes and goes to one job only`() {
        val file = text("ui/verifier/phpstorm-263-ignored-problems.txt").lines()
        val entries = file.filter { it.isNotBlank() && !it.startsWith("//") }
        val classes = setOf(
            "com.intellij.execution.testframework.sm.runner.SMTestLocator",
            "com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties",
            "com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil",
            "com.intellij.execution.testframework.sm.ServiceMessageBuilder",
            "com.intellij.execution.testframework.sm.runner.SMTestProxy",
        )
        assertEquals(classes.map { "\${pluginId}::Access to unresolved class $it" }.toSet(), entries.toSet())
        assertEquals(5, entries.size)
        entries.forEach { entry ->
            val comment = file[file.indexOf(entry) - 1]
            assertTrue(comment.startsWith("// Smoke test PS-263.7307.215"), "no smoke-test evidence above $entry")
        }
        assertTrue(file.any { it.startsWith("// Bug report:") }, "the bug report line is missing")
        val pluginId = Regex("<id>([^<]+)</id>").find(text("ui/src/main/resources/META-INF/plugin.xml"))!!.groupValues[1]
        assertTrue(file.none { pluginId in it }, "the plugin id is written out; use \${pluginId}")

        val flag = "-PverifierIgnoredProblems=ui/verifier/phpstorm-263-ignored-problems.txt"
        assertTrue(flag !in ci)
        val withFlag = jobs(release).filterValues { "verifierIgnoredProblems" in it }
        assertEquals(setOf("verifier-phpstorm-263"), withFlag.keys)
        val job = withFlag.values.single()
        assertTrue(flag in job && "-PverifierIde=PS-263.7307.215" in job, job)
    }

    @Test
    fun `the weekly workflow never gates a release and runs PhpStorm 263 without the exemption`() {
        val weekly = text(".github/workflows/weekly.yml")
        assertTrue("weekly" !in release, "release.yml must not depend on the weekly workflow")
        assertTrue("verifierIgnoredProblems" !in weekly && "secrets." !in weekly)
        assertTrue("-PverifierIde=PS-263.7307.215" in jobs(weekly).getValue("phpstorm-263"))
        assertTrue("schedule:" in weekly && "issues: write" in weekly)
    }

    @Test
    fun `no workflow selects the local-only IDE profile`() {
        val workflows = Files.list(root.resolve(".github/workflows")).use { s -> s.filter { it.fileName.toString().endsWith(".yml") }.toList() }
        assertTrue(workflows.size >= 4, workflows.toString())
        for (workflow in workflows) {
            // Comments may name the profile, as ci.yml's header does; only what runs counts.
            val text = Files.readAllLines(workflow).filterNot { it.trimStart().startsWith("#") }.joinToString("\n")
            assertTrue("integrationIde" !in text && "MUTATION_IT_LICENSE" !in text, "$workflow selects the local-only IDE profile (ADR 0007)")
        }
    }

    @Test
    fun `testUi runs every shard on both OSes, on IntelliJ IDEA 2025_3 and the newest release the Verifier checks`() {
        val job = jobs(ci).getValue("testui")
        fun list(key: String) = Regex("""(?m)^\s+$key: \[([^]]+)]""").find(job)?.groupValues?.get(1)?.split(',')?.map { it.trim().trim('"') }.orEmpty()
        assertEquals(listOf("ubuntu-latest", "windows-latest"), list("os"))
        val shards = java.util.Properties().apply { Files.newBufferedReader(root.resolve("ui/src/testUi/shards.properties")).use(::load) }.stringPropertyNames()
        assertEquals(shards, list("shard").toSet(), "the matrix runs exactly the shards of ui/src/testUi/shards.properties")
        val newestIu = matrixIdes(jobs(ci).getValue("verifier")).filter { it.startsWith("IU-") }.map { it.removePrefix("IU-") }.maxBy { v -> (v.split('.').map(String::toInt) + listOf(0, 0, 0)).take(3).fold(0L) { a, p -> a * 1000 + p } }
        assertEquals(listOf("2025.3", newestIu), list("idea"))
        assertTrue("-PtestUiIdeVersion=\${{ matrix.idea }} -PtestUiShard=\${{ matrix.shard }}" in job)
        // The budget is enforced: every testUi run step times out at 20 minutes (15 plus slack), below the job's limit.
        val steps = Regex("""(?m)^\s{8}timeout-minutes: (\d+)""").findAll(job).map { it.groupValues[1].toInt() }.toList()
        assertEquals(listOf(20, 20), steps, "testUi run step timeouts")
        // One IDE cache entry per OS and release: a key that hashes a build file stores a new 1.5 GB copy on every edit.
        assertTrue("key: starter-ide-\${{ runner.os }}-\${{ matrix.idea }}-v1" in job && "hashFiles" !in job, "Starter cache key")
    }
}
