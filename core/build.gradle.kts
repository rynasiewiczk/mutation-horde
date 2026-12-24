plugins {
    kotlin("jvm")
    `java-library`
}

group = "pl.rynasiewicz"

kotlin {
    jvmToolchain(21)
}

repositories {
    mavenCentral()
}

// No IntelliJ Platform plugin and no platform dependency: a com.intellij import in this module does not
// compile (ADR 0002).
dependencies {
    api("com.fasterxml.jackson.core:jackson-databind:2.18.2")
    api("com.networknt:json-schema-validator:1.5.9")
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform {
        excludeTags("adapter")
    }
    // WizardEquivalenceTest and DartFixtureConfigTest read the validation/dart fixture's config.
    val dartFixture = layout.projectDirectory.dir("../validation/dart")
    systemProperty("mutation.dartFixtureDir", dartFixture.asFile.canonicalPath)
    // An edit to the fixture's config must rerun the test, not leave it up to date.
    inputs.files(dartFixture.file(".mutation-controller.json"), dartFixture.file("wizard-local.json"), dartFixture.file("pubspec.yaml"), dartFixture.file(".gitignore"))
        .withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("dartFixture")
    // ChangelogRulesTest, ReleasingDocTest, ConfigReferenceTest, ReadmeTest and PublishedSchemasTest read these repository files: an edit must rerun them.
    inputs.files(layout.projectDirectory.file("../CHANGELOG.md"), layout.projectDirectory.file("../RELEASING.md"), layout.projectDirectory.file("../docs/config-reference.md"), layout.projectDirectory.file("../README.md"), fileTree(layout.projectDirectory.dir("../schema")))
        .withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("releaseFiles")
}

// Tests tagged "adapter" in this module run real tools (the wizard fixtures, Stryker.NET's prepare); `test`
// leaves them out. `./gradlew adapterContractTest` runs this task and ui's.
val adapterContractTest by tasks.registering(Test::class) {
    description = "Runs the core tests that need real adapter tools."
    group = "verification"
    testClassesDirs = tasks.test.get().testClassesDirs
    classpath = tasks.test.get().classpath
    useJUnitPlatform {
        includeTags("adapter")
    }
    outputs.upToDateWhen { false }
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
    inputs.files(fileTree(sources.resolve("pit/listener")) { exclude("build/**", ".gradle/**") })
    outputs.dir(bundledAdaptersDir)
    doLast {
        // The PIT listener ships prebuilt (reproducible, see its build.gradle.kts), so no machine needs a build step.
        val listenerDir = sources.resolve("pit/listener")
        val wrapper = listenerDir.resolve(if (System.getProperty("os.name").startsWith("Windows")) "gradlew.bat" else "gradlew")
        val build = ProcessBuilder(wrapper.path, "-q", "-p", listenerDir.path, "jar").redirectErrorStream(true).start()
        val buildLog = build.inputStream.bufferedReader().readText()
        check(build.waitFor() == 0) { "pit listener build failed:\n$buildLog" }
        val listenerVersion = listenerDir.resolve("build.gradle.kts").readLines().first { it.startsWith("version = ") }.substringAfter('"').substringBefore('"')
        val listenerJar = listenerDir.resolve("build/libs/pit-listener-$listenerVersion.jar")
        val root = bundledAdaptersDir.get().asFile.resolve("bundled-adapters")
        root.deleteRecursively()
        for ((name, output) in buildOutput) {
            val source = sources.resolve(name)
            val files = AdapterBundle.files(source, output, warn = logger::warn)
            val target = root.resolve(name)
            target.mkdirs()
            val extra = if (name == "pit") {
                // lib/ is for `java -cp`; m2/ is a Maven repository holding only this listener, passed as
                // -Dmaven.repo.local.tail. The pom has no dependencies (PIT supplies its own classes) and no timestamps.
                val m2 = "m2/pl/rynasiewicz/mutationtesting/pit-listener/$listenerVersion"
                val pom = layout.buildDirectory.file("generated/pit-listener-$listenerVersion.pom").get().asFile
                pom.parentFile.mkdirs()
                pom.writeText(
                    """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>pl.rynasiewicz.mutationtesting</groupId>
  <artifactId>pit-listener</artifactId>
  <version>$listenerVersion</version>
</project>
""".replace("\r\n", "\n"),
                )
                mapOf("lib/${listenerJar.name}" to listenerJar, "$m2/${listenerJar.name}" to listenerJar, "$m2/pit-listener-$listenerVersion.pom" to pom)
            } else {
                emptyMap()
            }
            AdapterBundle.writeZip(source, files, target.resolve("files.zip"), extra)
            val bundle = mapOf("files" to (files + extra.keys).sorted(), "executables" to AdapterBundle.executables(source, files))
            target.resolve("bundle.json").writeText(groovy.json.JsonOutput.toJson(bundle))
        }
        root.resolve("index.json").writeText(groovy.json.JsonOutput.toJson(buildOutput.keys.toList()))
    }
}
// The tag the in-IDE docs links point at (DocsLinks, release spec 20): the release tag the release workflow passes as
// -PreleaseTag, `main` for a local build.
val docsTagDir = layout.buildDirectory.dir("generated/docs-tag")
val generateDocsTag by tasks.registering {
    description = "Writes the docs links' tag (-PreleaseTag, else main) into the controller's resources."
    val tag = providers.gradleProperty("releaseTag").orElse("main")
    inputs.property("tag", tag)
    outputs.dir(docsTagDir)
    doLast {
        docsTagDir.get().file("pl/rynasiewicz/mutationtesting/release/docs-tag.properties").asFile.apply { parentFile.mkdirs() }.writeText("tag=${tag.get()}\n")
    }
}
sourceSets.main {
    resources.srcDir(files(bundledAdaptersDir).builtBy(bundleAdapters))
    resources.srcDir(files(docsTagDir).builtBy(generateDocsTag))
}
