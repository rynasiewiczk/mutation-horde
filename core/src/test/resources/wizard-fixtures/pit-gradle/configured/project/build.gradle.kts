// The pit-gradle descriptor's listener snippet applied to a minimal Kotlin JVM project.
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
    pitest("pl.rynasiewicz.mutationtesting:pit-listener:1.0.0")
}

tasks.test {
    useJUnitPlatform()
}

pitest {
    pitestVersion = "1.30.1"
    junit5PluginVersion = "1.2.3"
    targetClasses = listOf("*")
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

val describe by tasks.registering(JavaExec::class) {
    classpath = configurations["pitest"]
    mainClass = "pl.rynasiewicz.mutationtesting.pit.Describe"
    args("--mutators", pitest.mutators.getOrElse(emptySet()).joinToString(","), "--input", buildFile.absolutePath)
}
