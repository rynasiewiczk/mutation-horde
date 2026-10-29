// Spike: SMTRunner console fed by a fake adapter (Phase 1). Throwaway.
import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType

plugins {
    kotlin("jvm") version "2.3.20"
    id("org.jetbrains.intellij.platform") version "2.18.1"
}

group = "pl.rynasiewicz"
version = "0.0.1-spike"

kotlin {
    jvmToolchain(21)
}

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        intellijIdea("2025.3")
    }
}

intellijPlatform {
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "253"
            untilBuild = provider { null }
        }
    }
    buildSearchableOptions = false
    instrumentCode = false
    pluginVerification {
        ides {
            create(IntelliJPlatformType.IntellijIdea, "2025.3")
            recommended()
        }
    }
}

// Open the spike's sandbox straight on the StrykerJS project, which carries the run configurations.
tasks.runIde {
    args(layout.projectDirectory.dir("../strykerjs").asFile.canonicalPath)
}
