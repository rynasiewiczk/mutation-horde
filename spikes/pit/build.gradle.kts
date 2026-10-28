// Spike: PIT on the mutation plugin's own Kotlin code (Phase 1). Throwaway.
// Compiles ../../ui's sources with the same platform setup, leaving ui/ untouched.
//   ./gradlew pitest                         plain run
//   ./gradlew pitest -PkotlinExcludes=pit      Kotlin exclusions through PIT's own options
//   ./gradlew pitest -PkotlinExcludes=adapter  Kotlin exclusions by mutant description
//   ./gradlew pitest -PwithHistory=true      explicit history files under build/
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    kotlin("jvm") version "2.3.20"
    id("org.jetbrains.intellij.platform") version "2.18.1"
    id("info.solidsoft.pitest") version "1.19.0"
}

group = "pl.rynasiewicz"
version = "0.0.1-spike"

val ui = layout.projectDirectory.dir("../../ui")

kotlin {
    jvmToolchain(25)
}

sourceSets {
    main {
        kotlin.srcDir(ui.dir("src/main/kotlin"))
        resources.srcDir(ui.dir("src/main/resources"))
    }
    test {
        kotlin.srcDir(ui.dir("src/test/kotlin"))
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
        local(providers.gradleProperty("androidStudioPath"))
        testFramework(TestFrameworkType.Platform)
    }
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    pitest(project(":listener"))
}

intellijPlatform {
    buildSearchableOptions = false
    instrumentCode = false
}

tasks.test {
    useJUnitPlatform()
}

val out = layout.buildDirectory.dir("pit-out")

pitest {
    pitestVersion = "1.30.1"
    junit5PluginVersion = "1.2.3"
    targetClasses = listOf("pl.rynasiewicz.mutationtesting.*")
    outputFormats = listOf("XML", "CONTROLLER_EVENTS")
    timestampedReports = false
    threads = 4
    pluginConfiguration.putAll(mapOf(
        "eventsFile" to out.get().file("events.ndjson").asFile.path,
        "reportPath" to out.get().file("mutation-report.json").asFile.path,
        "workspaceRoot" to ui.asFile.path,
    ))
    if (providers.gradleProperty("kotlinExcludes").orNull == "adapter") {
        pluginConfiguration.put("excludeDescriptions", "removed call to kotlin/jvm/internal/Intrinsics::.*")
    }
    if (providers.gradleProperty("kotlinExcludes").orNull == "pit") {
        avoidCallsTo = listOf("kotlin.jvm.internal")
        excludedClasses = listOf("*\$WhenMappings", "*\$Companion")
        excludedMethods = listOf("component*", "copy", "copy\$default", "*\$default", "hashCode", "equals", "toString")
    }
    if (providers.gradleProperty("withHistory").isPresent) {
        historyInputLocation = layout.buildDirectory.file("pit-history/history.bin")
        historyOutputLocation = layout.buildDirectory.file("pit-history/history.bin")
    }
}

// The IntelliJ Platform plugin puts the IDE jars (Kotlin stdlib, Gson, platform) on the test
// task's classpath only, not on testRuntimeClasspath, which is all gradle-pitest-plugin reads.
tasks.named<info.solidsoft.gradle.pitest.PitestTask>("pitest") {
    additionalClasspath.from(tasks.test.map { it.classpath })
}
