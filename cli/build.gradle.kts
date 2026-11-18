plugins {
    kotlin("jvm")
    application
}

group = "pl.rynasiewicz"

kotlin {
    jvmToolchain(21)
}

repositories {
    mavenCentral()
}

// Depends on core only (ADR 0029): no IntelliJ Platform artifact reaches this classpath.
dependencies {
    implementation(project(":core"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application {
    applicationName = "mutation-controller"
    mainClass = "pl.rynasiewicz.mutationtesting.cli.MainKt"
}

tasks.test {
    useJUnitPlatform()
    // The boundary test reads the resolved classpath and the declared project dependencies.
    systemProperty("cli.runtimeClasspath", configurations.runtimeClasspath.get().files.joinToString(File.pathSeparator) { it.name })
    systemProperty("cli.projectDependencies", configurations.getByName("implementation").dependencies.withType<ProjectDependency>().joinToString(",") { it.path })
}
