// PIT adapter, Gradle preset: mutation-tests the plugin's own Kotlin code in ../../../../ui,
// compiled here with the plugin's platform setup so ui/'s build stays free of PIT.
// The controller passes its variables as properties:
//   ./gradlew pitest -PeventsFile=... -PreportPath=... -PworkspaceRoot=... [-Ptarget=a.kt,dir]
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    kotlin("jvm") version "2.3.20"
    id("org.jetbrains.intellij.platform") version "2.18.1"
    id("info.solidsoft.pitest") version "1.19.0"
}

val ui = layout.projectDirectory.dir("../../../../ui")
// ui/ depends on core (ADR 0002): its sources and test fixtures are compiled here too.
val core = layout.projectDirectory.dir("../../../../core")

kotlin {
    jvmToolchain(21)
}

sourceSets {
    main {
        kotlin.srcDir(ui.dir("src/main/kotlin"))
        kotlin.srcDir(core.dir("src/main/kotlin"))
        resources.srcDir(ui.dir("src/main/resources"))
        resources.srcDir(core.dir("src/main/resources"))
        // Written by core/'s `bundleAdapters`; tests read bundled-adapters/ from the classpath.
        resources.srcDir(core.dir("build/generated/bundled-adapters"))
        // Written by core/'s `generateDocsTag`; DocsLinks reads docs-tag.properties from the classpath.
        resources.srcDir(core.dir("build/generated/docs-tag"))
    }
    test {
        kotlin.srcDir(ui.dir("src/test/kotlin"))
        resources.srcDir(ui.dir("src/test/resources"))
        kotlin.srcDir(core.dir("src/test/kotlin"))
        resources.srcDir(core.dir("src/test/resources"))
    }
}

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        intellijIdea("2025.3")
        bundledPlugin("com.intellij.modules.json")
        testFramework(TestFrameworkType.Platform)
    }
    implementation("com.fasterxml.jackson.core:jackson-databind:2.18.2")
    implementation("com.networknt:json-schema-validator:1.5.9") {
        exclude(group = "org.slf4j")
    }
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("junit:junit:4.13.2")
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine:5.13.4")
    pitest("pl.rynasiewicz.mutationtesting:pit-listener:1.1.4")
}

intellijPlatform {
    buildSearchableOptions = false
    instrumentCode = false
}

// ui/'s tests read files relative to ui/.
tasks.test {
    useJUnitPlatform()
    workingDir = ui.asFile
}

fun required(name: String) = providers.gradleProperty(name).orNull
    ?: throw GradleException("-P$name is required; the mutation controller passes it")

pitest {
    // -PpitestVersion picks another 1.30.x (the contract matrix tests 1.30.0 and the newest 1.30.x, release spec 13).
    pitestVersion = providers.gradleProperty("pitestVersion").getOrElse("1.30.1")
    junit5PluginVersion = "1.2.3"
    targetClasses = listOf("pl.rynasiewicz.mutationtesting.*")
    // Platform tests need a sandbox IDE that PIT's minions cannot start; the contract and
    // adapter tests start processes and are too slow to run once per mutant.
    excludedTestClasses = listOf("*PlatformTest", "*.fake.*", "*.protocol.ContractSuiteTest", "*Adapter*Test",
        "*ConfigOverviewEditTest", "*ConfigOverviewViewTest",
        "*MutationRunControllerTest", "*WizardFixtureVerificationTest")
    // Tests read files relative to their own module, but a run has one working directory (the
    // workspace root), so each workspace runs only its own module's tests.
    excludedTestClasses.addAll(provider {
        val own = providers.gradleProperty("workspaceRoot").orNull?.let { file(it).canonicalFile } ?: ui.asFile.canonicalFile
        val other = if (own == core.asFile.canonicalFile) ui else core
        val tests = other.dir("src/test/kotlin").asFile
        tests.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(tests).path.removeSuffix(".kt").replace(File.separatorChar, '.') + "*" }.toList()
    })
    outputFormats = listOf("CONTROLLER_EVENTS")
    timestampedReports = false
    // Applies the workspace mutator selection to the mutators PIT generates.
    mutationEngine = "controller"
    // An include that names no known mutator leaves no mutants; that must not fail the build.
    failWhenNoMutations = false
    threads = 4
    // The platform's test framework runs in every minion: it needs the test task's module opens,
    // and its own system and log paths, or it writes into the IDE distribution in Gradle's cache.
    jvmArgs.set(provider {
        val sandbox = layout.buildDirectory.dir("pit-sandbox").get().asFile
        tasks.test.get().allJvmArgs.filter { it.startsWith("--add-opens") || it.startsWith("--add-exports") } +
            listOf("system", "config", "log").map { "-Didea.$it.path=${sandbox.resolve(it)}" } +
            // Set by core/'s test task too: WizardEquivalenceTest reads the validation/dart fixture.
            "-Dmutation.dartFixtureDir=${ui.dir("../validation/dart").asFile.canonicalPath}"
    })
    pluginConfiguration.putAll(provider {
        mapOf(
            "eventsFile" to required("eventsFile"),
            "reportPath" to required("reportPath"),
            "workspaceRoot" to required("workspaceRoot"),
            "target" to (providers.gradleProperty("target").orNull ?: ""),
            // Kotlin's null checks on parameters: equivalent mutants (found in the PIT spike).
            "excludeDescriptions" to "removed call to kotlin/jvm/internal/Intrinsics::.*",
        )
    })
}

// The IntelliJ Platform plugin puts the IDE jars (Kotlin stdlib, Gson, platform) on the test
// task's classpath only, not on testRuntimeClasspath, which is all gradle-pitest-plugin reads.
// Taken as plain files so that pitest does not depend on running the test task first.
tasks.named<info.solidsoft.gradle.pitest.PitestTask>("pitest") {
    additionalClasspath.from(provider { tasks.test.get().classpath.files })
    workingDir = providers.gradleProperty("workspaceRoot").map { file(it) }.getOrElse(ui.asFile)
    outputs.upToDateWhen { false }
    val bundled = core.dir("build/generated/bundled-adapters/bundled-adapters").asFile
    doFirst {
        if (!bundled.resolve("index.json").isFile) {
            throw GradleException("$bundled is missing; run core's `bundleAdapters` task first")
        }
    }
}

// The protocol's `describe` command: PIT's tool classpath (pitest and the listener) with this
// build's mutator setting, so it reports the pitest version and mutators the run will use.
val describe by tasks.registering(JavaExec::class) {
    classpath = configurations["pitest"]
    mainClass = "pl.rynasiewicz.mutationtesting.pit.Describe"
    args(listOf("--mutators", pitest.mutators.getOrElse(emptySet()).joinToString(","), "--input", buildFile.absolutePath))
}

// Diff runs: the listener filters in PIT's main process, which is this JavaExec's child, so the
// controller's MUTATION_CHANGED_LINES must reach it unchanged. Fails when the task's environment
// drops or rewrites the variable. Needs no compile: `MUTATION_CHANGED_LINES=x ./gradlew checkChangedLinesPassthrough`.
val checkChangedLinesPassthrough by tasks.registering {
    val pitestTask = tasks.named<info.solidsoft.gradle.pitest.PitestTask>("pitest")
    val expected = providers.environmentVariable("MUTATION_CHANGED_LINES")
    doLast {
        val want = expected.orNull ?: throw GradleException("set MUTATION_CHANGED_LINES to check the passthrough")
        val got = pitestTask.get().environment["MUTATION_CHANGED_LINES"]
        if (got != want) {
            throw GradleException("pitest's environment has MUTATION_CHANGED_LINES=$got, expected $want")
        }
        println("MUTATION_CHANGED_LINES reaches the pitest JVM")
    }
}
