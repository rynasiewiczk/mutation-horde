import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    kotlin("jvm") version "2.3.20"
    id("org.jetbrains.intellij.platform") version "2.18.1"
}

group = "pl.rynasiewicz"
// x.y.z+w from gradle.properties; a build that runs buildPlugin bumps z there first.
// x, y and w are edited by hand.
val pluginVersionFile = file("gradle.properties")
version = if (gradle.startParameter.taskNames.any { it.substringAfterLast(':') == "buildPlugin" }) {
    PluginVersion.bumpInFile(pluginVersionFile)
} else {
    PluginVersion.readFromFile(pluginVersionFile)
}.toString()

kotlin {
    jvmToolchain(21)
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
        // The platform provides SLF4J; a second copy in the plugin classloader clashes.
        exclude(group = "org.slf4j")
    }
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    // Platform tests (BasePlatformTestCase) are JUnit 4; the vintage engine runs them on the JUnit Platform.
    testImplementation("junit:junit:4.13.2")
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine:5.13.4")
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

// The reference adapters under ../adapters, bundled as resources for the configuration wizard to
// extract: bundled-adapters/index.json lists them, <adapter>/bundle.json lists each one's files and
// executables, and <adapter>/files.zip holds them (a zip, because resource processing drops dotfiles
// such as .gitignore). The adapter set and each one's build output (extract.buildOutput) come from the
// descriptors; that output, project test folders and untracked files are left out (AdapterBundle).
val bundledAdaptersDir = layout.buildDirectory.dir("generated/bundled-adapters")
val descriptorDir = layout.projectDirectory.dir("src/main/resources/adapters").asFile
val bundleAdapters by tasks.registering {
    description = "Copies the reference adapters into the plugin's resources."
    val sources = layout.projectDirectory.dir("../adapters").asFile
    val buildOutput = AdapterBundle.buildOutputByAdapter(descriptorDir)
    inputs.files(fileTree(descriptorDir))
    inputs.files(buildOutput.map { (name, output) -> fileTree(sources.resolve(name)) { exclude(AdapterBundle.inputExcludes(output)) } })
    outputs.dir(bundledAdaptersDir)
    doLast {
        val root = bundledAdaptersDir.get().asFile.resolve("bundled-adapters")
        root.deleteRecursively()
        for ((name, output) in buildOutput) {
            val source = sources.resolve(name)
            val files = AdapterBundle.files(source, output, warn = logger::warn)
            val target = root.resolve(name)
            target.mkdirs()
            AdapterBundle.writeZip(source, files, target.resolve("files.zip"))
            val bundle = mapOf("files" to files, "executables" to AdapterBundle.executables(source, files))
            target.resolve("bundle.json").writeText(groovy.json.JsonOutput.toJson(bundle))
        }
        root.resolve("index.json").writeText(groovy.json.JsonOutput.toJson(buildOutput.keys.toList()))
    }
}
sourceSets.main {
    resources.srcDir(files(bundledAdaptersDir).builtBy(bundleAdapters))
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
