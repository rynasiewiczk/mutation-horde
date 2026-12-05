import java.security.MessageDigest

// PIT plugin jar for the mutation controller: planReady, mutantTested, the report-schema report
// and runFinished. Build-tool independent; each adapter descriptor puts it on PIT's tool classpath.
plugins {
    `java-library`
    `maven-publish`
}

group = "pl.rynasiewicz.mutationtesting"
version = "1.1.4"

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

// Same sources, same bytes: the plugin zip carries this jar, so a rebuild must hash identically.
tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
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

// Builds the jar a second time, under another name, and fails unless both have the same SHA-256.
val jarAgain by tasks.registering(Jar::class) {
    archiveFileName = "again.jar"
    destinationDirectory = layout.buildDirectory.dir("reproducibility")
    from(sourceSets.main.get().output)
    manifest.attributes(tasks.jar.get().manifest.attributes)
}
val checkReproducibleJar by tasks.registering {
    description = "Fails unless two builds of the jar are byte-identical."
    group = "verification"
    val first = tasks.jar.flatMap { it.archiveFile }
    val second = jarAgain.flatMap { it.archiveFile }
    dependsOn(tasks.jar, jarAgain)
    doLast {
        fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        check(sha(first.get().asFile) == sha(second.get().asFile)) { "pit-listener jar is not reproducible" }
    }
}
tasks.check { dependsOn(checkReproducibleJar) }
