plugins {
    `kotlin-dsl`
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

// The version logic lives in core/ (plain Kotlin, unit-tested there); the build compiles the same sources.
sourceSets.main {
    kotlin.srcDir("../core/src/main/kotlin/pl/rynasiewicz/mutationtesting/release")
}
