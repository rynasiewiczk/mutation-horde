// A minimal Kotlin JVM project as a user has it before adding PIT: no plugin, no listener.
plugins {
    kotlin("jvm") version "2.3.20"
}

kotlin {
    jvmToolchain(21)
}

repositories {
    mavenCentral()
}

dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}
