// Spike: PIT plugin jar (events listener, planReady interceptor, report-schema writer).
plugins {
    `java-library`
}

repositories {
    mavenCentral()
}

dependencies {
    compileOnly("org.pitest:pitest-entry:1.30.1")
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 11
}
