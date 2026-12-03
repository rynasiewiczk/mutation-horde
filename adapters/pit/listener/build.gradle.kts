// PIT plugin jar for the mutation controller: planReady, mutantTested, the report-schema report
// and runFinished. Build-tool independent; each adapter descriptor puts it on PIT's tool classpath.
plugins {
    `java-library`
    `maven-publish`
}

group = "pl.rynasiewicz.mutationtesting"
version = "1.1.3"

repositories {
    mavenCentral()
}

val pitest = "1.30.1"

dependencies {
    compileOnly("org.pitest:pitest-entry:$pitest")
    testImplementation("org.pitest:pitest-entry:$pitest")
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(21)
}

// PIT supports Java 11 runtimes; the jar must load in any of them.
tasks.withType<JavaCompile>().configureEach {
    options.release = 11
}

tasks.test {
    useJUnitPlatform()
}

// Describe reports this as the adapter version.
tasks.jar {
    // PIT refuses an engine plugin whose jar manifest lacks Implementation-Title, -Vendor or -Version.
    manifest.attributes(
        "Implementation-Title" to project.name,
        "Implementation-Vendor" to project.group,
        "Implementation-Version" to project.version,
    )
}

// The `pit-maven` descriptor's `prepare` installs the jar into the local Maven repository.
publishing {
    publications {
        create<MavenPublication>("listener") {
            from(components["java"])
        }
    }
}
