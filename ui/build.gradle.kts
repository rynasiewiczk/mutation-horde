import org.jetbrains.intellij.platform.gradle.TestFrameworkType

import pl.rynasiewicz.mutationtesting.release.PluginVersion

plugins {
    kotlin("jvm")
    id("org.jetbrains.intellij.platform")
}

group = "pl.rynasiewicz"
evaluationDependsOn(":core")
val coreTestOutput = project(":core").extensions.getByType<SourceSetContainer>()["test"].output
// Plain SemVer. CI passes -PreleaseVersion=<from the v tag>; a local build is <pluginVersion>-dev.<shortsha>
// and never uploaded. Nothing here writes to the source tree.
val releaseVersion = providers.gradleProperty("releaseVersion").orNull
version = if (releaseVersion != null) {
    PluginVersion.parse(releaseVersion).toString()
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

// The only place the IDE and the Starter/Driver version are chosen (ADR 0034). Starter's artifacts follow the
// platform build of this IDE; a bump is its own commit.
val integrationIdeVersion = "2025.3"

repositories {
    mavenCentral()
    maven("https://cache-redirector.jetbrains.com/intellij-dependencies")
    intellijPlatform {
        defaultRepositories()
    }
}

val integrationTestSourceSet = sourceSets.create("integrationTest")

dependencies {
    intellijPlatform {
        intellijIdea(integrationIdeVersion)
        bundledPlugin("com.intellij.modules.json")
        testFramework(TestFrameworkType.Platform)
        // Starter and Driver only on the integrationTest source set (ADR 0034).
        testFramework(TestFrameworkType.Starter, configurationName = "integrationTestImplementation")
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

    "integrationTestImplementation"(kotlin("stdlib"))
    // The platform artifacts exclude coroutines; Starter needs them in the test JVM.
    "integrationTestImplementation"("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    "integrationTestImplementation"("org.junit.jupiter:junit-jupiter:5.13.4")
    "integrationTestRuntimeOnly"("org.junit.platform:junit-platform-launcher")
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
}

// Opening an editor in a platform test makes the LSP service ask every LSP provider about the file,
// on a pooled thread. The bundled Vue provider fails to initialise headless, and the test logger
// fails whichever test is running at that moment. The plugin under test needs no Vue support.
tasks.prepareTestSandbox {
    disabledPlugins.add("org.jetbrains.plugins.vue")
}

// The wizard equivalence test reads this repo's `mobile/app` (pubspec.yaml and hand-written config).
tasks.withType<Test>().configureEach {
    systemProperty("mutation.appDir", layout.projectDirectory.dir("../../..").asFile.canonicalPath)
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

// Real IDE with the built zip installed (ADR 0034). Slow and needs a large IDE download on a cold cache, so it
// is not part of `check`; run it with `./gradlew :ui:integrationTest`.
val integrationTest by tasks.registering(Test::class) {
    description = "Starts a real IDE with the built plugin zip (Starter + Driver)."
    group = "verification"
    testClassesDirs = integrationTestSourceSet.output.classesDirs
    classpath = integrationTestSourceSet.runtimeClasspath
    useJUnitPlatform()
    dependsOn(tasks.buildPlugin)
    systemProperty("path.to.build.plugin", tasks.buildPlugin.flatMap { it.archiveFile }.get().asFile.absolutePath)
    systemProperty("integration.ide.version", integrationIdeVersion)
    systemProperty("integration.fixtures.dir", layout.projectDirectory.dir("src/integrationTest/resources/fixtures").asFile.path)
    outputs.upToDateWhen { false }
}
