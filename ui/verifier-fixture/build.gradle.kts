// A plugin the Plugin Verifier must reject (release spec 10): an application component makes it non-dynamic, and
// one class it references is left out of the zip (an unresolved class, which check.sh ignores in its second run).
// Verifier settings come from the root build script, as for ui/. Built only with -PverifierFixture=true.
plugins {
    java
    id("org.jetbrains.intellij.platform")
}

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(21)
}

version = "1.0.0"

val stub: SourceSet = sourceSets.create("stub")

dependencies {
    intellijPlatform {
        intellijIdea("2025.3")
    }
    // Compiled against, never packaged: the zip references fixture.Missing without containing it.
    compileOnly(stub.output)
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
}
