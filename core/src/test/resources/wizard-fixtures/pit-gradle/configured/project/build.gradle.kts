// The pit-gradle descriptor's listener snippet (no listener line: the init script supplies the jar and describe) applied to a minimal Kotlin JVM project.
plugins {
    kotlin("jvm") version "2.3.20"
    id("info.solidsoft.pitest") version "1.19.0"
}

kotlin {
    jvmToolchain(21)
}

repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

pitest {
    pitestVersion = "1.30.1"
    junit5PluginVersion = "1.2.3"
    targetClasses = listOf("demo.*")
    outputFormats = listOf("CONTROLLER_EVENTS")
    timestampedReports = false
    mutationEngine = "controller"
    failWhenNoMutations = false
    pluginConfiguration.putAll(provider {
        listOf("eventsFile", "reportPath", "workspaceRoot", "target", "tests")
            .associateWith { providers.gradleProperty(it).getOrElse("") } +
            mapOf("excludeDescriptions" to "removed call to kotlin/jvm/internal/Intrinsics::.*")
    })
}
