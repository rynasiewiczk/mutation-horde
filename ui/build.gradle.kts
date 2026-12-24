import java.time.Duration
import java.util.Properties
import org.jetbrains.changelog.Changelog
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

import pl.rynasiewicz.mutationtesting.release.ChangelogRules
import pl.rynasiewicz.mutationtesting.release.DocsLinks
import pl.rynasiewicz.mutationtesting.release.PluginVersion
import pl.rynasiewicz.mutationtesting.release.ReleaseTag

plugins {
    kotlin("jvm")
    id("org.jetbrains.intellij.platform")
    id("org.jetbrains.changelog")
}

group = "pl.rynasiewicz"
evaluationDependsOn(":core")
val coreTestOutput = project(":core").extensions.getByType<SourceSetContainer>()["test"].output
// Plain SemVer. The release workflow passes -PreleaseTag=<the v tag>: vX.Y.Z publishes to the stable channel,
// vX.Y.Z-beta.N to `beta` (ReleaseTag; spec 2-4). A local build is <pluginVersion>-dev.<shortsha> and never uploaded.
// Nothing here writes to the source tree.
val releaseTag = providers.gradleProperty("releaseTag").orNull?.let(ReleaseTag::parse)
version = if (releaseTag != null) {
    releaseTag.version.toString()
} else {
    val sha = runCatching {
        ProcessBuilder("git", "rev-parse", "--short=7", "HEAD").directory(rootDir).redirectErrorStream(true).start()
            .inputStream.bufferedReader().readText().trim()
    }.getOrDefault("").ifEmpty { "nogit" }
    val base = file("gradle.properties").readLines().first { it.startsWith("pluginVersion=") }.substringAfter('=').trim()
    PluginVersion.parse(base).dev(sha).toString()
}

kotlin {
    jvmToolchain(21)
    // The platform's ToolWindowFactory defaults are deprecated; without this the compiler copies them into our class.
    compilerOptions { freeCompilerArgs.add("-jvm-default=no-compatibility") }
}

// The IDE the plugin compiles against and the one the testUi suite starts (ADR 0007). Starter's artifacts
// follow its platform build; a platform upgrade is its own commit.
val integrationIdeVersion = "2025.3"

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        intellijIdea(integrationIdeVersion)
        bundledPlugin("com.intellij.modules.json")
        testFramework(TestFrameworkType.Platform)
    }
    // The platform supplies the Kotlin standard library, annotations and SLF4J; a second copy in the
    // plugin classloader clashes.
    implementation(project(":core")) {
        exclude(group = "org.jetbrains.kotlin")
        exclude(group = "org.jetbrains", module = "annotations")
        exclude(group = "org.slf4j")
    }
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.2")
    implementation("com.networknt:json-schema-validator:1.5.9") {
        // The platform provides SLF4J; a second copy in the plugin classloader clashes.
        exclude(group = "org.slf4j")
    }
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    // Test fixtures shared with core (protocol and wizard fixtures, fake adapters).
    testImplementation(coreTestOutput)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    // Platform tests (BasePlatformTestCase) are JUnit 4; the vintage engine runs them on the JUnit Platform.
    testImplementation("junit:junit:4.13.2")
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine:5.13.4")

    // Starter, Driver and JUnit Jupiter come with the platform plugin's testUi suite, on its own
    // configurations only (ADR 0007). The platform artifacts exclude coroutines and the Starter graph
    // pulls JUnit Vintage.
    "testUiImplementation"(kotlin("stdlib"))
    "testUiImplementation"("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    "testUiImplementation"("org.junit.jupiter:junit-jupiter:5.13.4")
    "testUiRuntimeOnly"("junit:junit:4.13.2")
    "testUiRuntimeOnly"("org.junit.platform:junit-platform-launcher")
}

intellijPlatform {
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "253"
            untilBuild = provider { null }
        }
    }
    buildSearchableOptions = false
    instrumentCode = false
    // Release spec 17: only the release workflow's publish job has these variables (GitHub `release` environment);
    // its dry run signs with a throwaway certificate it makes itself. Nothing here reads a file or a default key.
    signing {
        certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN")
        privateKey = providers.environmentVariable("PRIVATE_KEY")
        password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
    }
    // One channel per tag, from the tag (spec 4): stable to `default`, vX.Y.Z-beta.N to `beta`.
    publishing {
        token = providers.environmentVariable("PUBLISH_TOKEN")
        channels = listOf(releaseTag?.channel ?: "default")
    }
}

// CHANGELOG.md (release spec 18). Hand-written; CI only reads it. The release PR runs
// `:ui:patchChangelog -PreleaseTag=vX.Y.Z` to turn [Unreleased] into the version's section.
changelog {
    path = rootProject.file("CHANGELOG.md").path
    version = project.version.toString()
    groups = listOf("Added", "Changed", "Deprecated", "Removed", "Fixed", "Security", "Platform support", ChangelogRules.ADAPTER_CONTRACT, ChangelogRules.KNOWN_ISSUES)
    repositoryUrl = "https://github.com/rynasiewiczk/mutation-horde"
}
tasks.patchChangelog {
    doFirst {
        if (releaseTag == null || releaseTag.channel != null) {
            throw GradleException("patchChangelog makes a release section: pass the stable tag, -PreleaseTag=vX.Y.Z (a beta creates no section)")
        }
    }
}
// <change-notes>: a stable tag renders its own section, and a missing section fails the build (changelog.get); a beta
// tag renders [Unreleased] under a pre-release header; a local build renders [Unreleased] unchecked. A tagged build also
// fails when the section lacks the Adapter contract lines or Known issues (ChangelogRules).
// The description's docs links point at the release tag, as the in-IDE ones do (spec 20, 21): main for a local build.
val pluginXmlFile = layout.projectDirectory.file("src/main/resources/META-INF/plugin.xml")
intellijPlatform {
    pluginConfiguration {
        description = providers.fileContents(pluginXmlFile).asText.map { xml ->
            val text = xml.substringAfter("<description><![CDATA[", "").substringBefore("]]></description>")
            check(text.isNotBlank()) { "no <description><![CDATA[...]]></description> in plugin.xml" }
            text.replace(DocsLinks.TAG, providers.gradleProperty("releaseTag").getOrElse(DocsLinks.UNRELEASED))
        }
        changeNotes = provider {
            val tag = releaseTag
            val item = (if (tag == null || tag.channel != null) changelog.getUnreleased() else changelog.get(tag.version.toString()))
                .withHeader(false).withEmptySections(false)
            if (tag != null) {
                val problems = ChangelogRules.problems(changelog.renderItem(item, Changelog.OutputType.MARKDOWN))
                if (problems.isNotEmpty()) {
                    throw GradleException("CHANGELOG.md section for ${tag.version}: " + problems.joinToString("; "))
                }
            }
            val html = changelog.renderItem(item, Changelog.OutputType.HTML)
            if (tag == null) html else "<h2>${ChangelogRules.header(tag)}</h2>\n$html"
        }
    }
}

// -PpluginZip=<path>: verify and sign an already built zip instead of building one, so every release gate and the
// upload see the same file (the release workflow builds it once).
providers.gradleProperty("pluginZip").orNull?.let { zip ->
    val archive = rootProject.layout.projectDirectory.file(zip)
    tasks.verifyPlugin { archiveFile = archive }
    tasks.signPlugin { archiveFile = archive }
    // IPGP points verifyPluginSignature at build/distributions and lets publishPlugin fall back to a fresh
    // buildPlugin zip when signPlugin did no work; here both take signPlugin's output and nothing else.
    val signed = tasks.signPlugin.flatMap { it.signedArchiveFile }
    tasks.verifyPluginSignature {
        inputArchiveFile = signed
        dependsOn(tasks.signPlugin)
    }
    tasks.publishPlugin { archiveFiles.setFrom(signed) }
    // Fails unless publishPlugin uploads exactly the signed gated zip; the release dry run runs it without uploading.
    val checkPublishArchive by tasks.registering {
        description = "Checks that publishPlugin uploads the signed -PpluginZip and nothing else."
        dependsOn(tasks.verifyPluginSignature)
        val uploads = tasks.publishPlugin.map { it.archiveFiles }
        val expected = signed.map { it.asFile }
        doLast {
            val files = uploads.get().files
            check(files == setOf(expected.get()) && expected.get().isFile) {
                "publishPlugin would upload $files, not the signed gated zip ${expected.get()}"
            }
            logger.lifecycle("publishPlugin uploads ${expected.get()}")
        }
    }
    tasks.publishPlugin { setDependsOn(listOf(checkPublishArchive)) }
}

// -PstructureIgnoreWarnings=false: the release workflow fails on plugin-structure warnings too (spec 9).
tasks.verifyPluginStructure {
    ignoreWarnings = providers.gradleProperty("structureIgnoreWarnings").map { it.toBoolean() }.orElse(true)
}

// Opening an editor in a platform test makes the LSP service ask every LSP provider about the file,
// on a pooled thread. The bundled Vue provider fails to initialise headless, and the test logger
// fails whichever test is running at that moment. The plugin under test needs no Vue support.
tasks.prepareTestSandbox {
    disabledPlugins.add("org.jetbrains.plugins.vue")
}

tasks.test {
    useJUnitPlatform {
        excludeTags("adapter")
    }
}

// The reference adapters under ../adapters, run for real against the contract suite: minutes, not seconds.
// Also the wizard fixtures. Needs network access on a cold cache (Gradle/Maven wrappers, PIT, JUnit,
// Kotlin artifacts, `dart pub get`); a fixture whose tool is not installed is skipped, a too-old one fails.
val adapterContractTest by tasks.registering(Test::class) {
    description = "Runs the reference adapters through the protocol contract suite."
    group = "verification"
    testClassesDirs = tasks.test.get().testClassesDirs
    classpath = tasks.test.get().classpath
    useJUnitPlatform {
        includeTags("adapter")
    }
    // The platform's test framework is on the classpath: it needs the test task's module opens, and
    // its system and log paths, or it writes into the IDE distribution in Gradle's cache.
    jvmArgumentProviders += CommandLineArgumentProvider { tasks.test.get().allJvmArgs }
    dependsOn("prepareTestSandbox")
    val sandbox = layout.buildDirectory.dir("adapter-contract-sandbox").get().asFile
    systemProperty("idea.system.path", sandbox.resolve("system").path)
    systemProperty("idea.config.path", sandbox.resolve("config").path)
    systemProperty("idea.log.path", sandbox.resolve("log").path)
    outputs.upToDateWhen { false }
}

// Real IDE with the built zip installed (ADR 0007): the platform plugin's UI-test suite, src/testUi.
// Slow and needs a large IDE download on a cold cache, so it is not part of `check`; run it with
// `./gradlew :ui:testUi`. The suite sets path.to.build.plugin and ide.test.version (integrationIdeVersion).
//
// -PtestUiIdeVersion=<release>: the IntelliJ IDEA release the scenarios start instead of integrationIdeVersion (CI runs
//   2025.3 and the newest release); the plugin is still built against integrationIdeVersion.
// -PtestUiShard=<n>: only the scenario classes of shard n in src/testUi/shards.properties (CI runs one job per shard).
// -PintegrationIde=WS|RD: local only, never in CI (ADR 0007). The smoke scenario on WebStorm or Rider with the
//   developer's own licence: MUTATION_IT_LICENSE names the licence key file; -PintegrationIdePath=<installed IDE> uses
//   that installation instead of a download. checkIntegrationIde fails first when either is missing, so a missing
//   licence fails that task, never a scenario.
val testUiShards: Map<String, List<String>> = Properties().apply {
    layout.projectDirectory.file("src/testUi/shards.properties").asFile.reader().use(::load)
}.let { p -> p.stringPropertyNames().associateWith { p.getProperty(it).split(',').map(String::trim).filter(String::isNotEmpty) } }
val testUiShard = providers.gradleProperty("testUiShard").orNull
val integrationIde = providers.gradleProperty("integrationIde").orNull
val localIdes = mapOf("WS" to "WebStorm", "RD" to "Rider")

val checkIntegrationIde by tasks.registering {
    description = "Checks the local-only -PintegrationIde profile: a known product, a licence key file, an installed IDE if named."
    group = "verification"
    val ide = integrationIde
    val licence = providers.environmentVariable("MUTATION_IT_LICENSE")
    val idePath = providers.gradleProperty("integrationIdePath")
    onlyIf { ide != null }
    doLast {
        val product = localIdes[ide] ?: throw GradleException("-PintegrationIde=$ide: expected one of ${localIdes.keys.joinToString("|")}")
        // The key file's path is named, never its content.
        val key = licence.orNull?.takeIf(String::isNotBlank)
            ?: throw GradleException("-PintegrationIde=$ide needs your own $product licence: set MUTATION_IT_LICENSE to the path of its licence key file")
        if (!file(key).isFile) throw GradleException("-PintegrationIde=$ide: MUTATION_IT_LICENSE names no file ($key); it must be your $product licence key file")
        idePath.orNull?.let { if (!file(it).isDirectory) throw GradleException("-PintegrationIdePath: no installed $product at $it") }
    }
}

tasks.named<Test>("testUi") {
    timeout.set(Duration.ofMinutes(45))
    // A blocked IDE (a modal dialog) would otherwise hold a scenario for far longer than the task timeout.
    systemProperty("junit.jupiter.execution.timeout.testable.method.default", "15m")
    systemProperty("integration.fixtures.dir", layout.projectDirectory.dir("src/testUi/fixtures").asFile.path)
    providers.gradleProperty("testUiIdeVersion").orNull?.let { systemProperty("integration.ide.version", it) }
    if (integrationIde != null) {
        check(testUiShard == null) { "-PintegrationIde runs the smoke scenario only; leave out -PtestUiShard" }
        dependsOn(checkIntegrationIde)
        systemProperty("integration.ide", integrationIde)
        providers.gradleProperty("integrationIdePath").orNull?.let { systemProperty("integration.ide.path", it) }
        // The licence key file reaches the test JVM through the inherited MUTATION_IT_LICENSE; no property, so no log.
        filter { includeTestsMatching("*.PluginLoadsInRealIdeTest") }
    }
    if (testUiShard != null) {
        val classes = testUiShards[testUiShard] ?: throw GradleException("-PtestUiShard=$testUiShard: expected one of ${testUiShards.keys}")
        filter { classes.forEach { includeTestsMatching("*.$it") } }
        // A test class in no shard would never run in CI; one in two would run twice.
        val shards = testUiShards
        val compiled = testClassesDirs
        doFirst {
            val names = compiled.asFileTree.matching { include("**/*Test.class") }.files.map { it.name.removeSuffix(".class") }.toSet()
            val problems = names.mapNotNull { n ->
                val inShards = shards.filterValues { n in it }.keys
                if (inShards.size == 1) null else "$n is in ${if (inShards.isEmpty()) "no shard" else "shards $inShards"}"
            } + shards.values.flatten().filter { it !in names }.map { "$it is in shards.properties but is no test class" }
            check(problems.isEmpty()) { "src/testUi/shards.properties: ${problems.joinToString("; ")}" }
        }
    }
    outputs.upToDateWhen { false }
    // Each scenario's start and result in the console, so a CI log shows where a slow or hung suite spent its time.
    testLogging {
        events("started", "passed", "skipped", "failed")
    }
}

// Starter and Driver stay out of the classpaths of `test` and `adapterContractTest` (ADR 0007); checked by artifact
// name before either runs, so a dependency added to the wrong configuration fails here and not in a scenario.
val starterArtifacts = listOf("ide-starter", "driver-client", "driver-sdk", "driver-model")
listOf(tasks.test, adapterContractTest).forEach { task ->
    task.configure {
        doFirst {
            val offenders = classpath.files.filter { f -> starterArtifacts.any { f.name.contains(it) } }
            check(offenders.isEmpty()) { "${path}: Starter/Driver artifacts on the classpath: $offenders" }
        }
    }
}
