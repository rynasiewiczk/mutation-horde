// Plugin versions are declared once here; the subprojects apply the plugins without a version.
plugins {
    kotlin("jvm") version "2.3.20" apply false
    id("org.jetbrains.intellij.platform") version "2.20.1" apply false
}

// Manual validation run against the real tools (ADR 0001). Deliberately not a dependency of check or test:
// it takes minutes and needs dart, flutter, mvn and dotnet. Pass options with -PvalidationArgs="--adapter dart_mutant"
// (split on single spaces, so a value with a space cannot be passed; run validate.sh directly for that).
// VALIDATE_BASH names the bash to use. On Windows it is required: `bash` there resolves to System32ash.exe (WSL),
// where the tools are usually missing, so the task refuses to guess.
tasks.register<Exec>("validationTest") {
    group = "verification"
    description = "Runs validation/validate.sh against the fixtures; exit 1 (a scenario failed) or 2 (setup error) fails the build."
    dependsOn(":cli:installDist")
    workingDir = projectDir
    val bash = providers.environmentVariable("VALIDATE_BASH").orNull
    val windows = System.getProperty("os.name").startsWith("Windows")
    val extra = providers.gradleProperty("validationArgs").orNull?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()
    doFirst {
        if (windows && bash == null) {
            throw GradleException("Set VALIDATE_BASH to Git Bash (for example C:/Program Files/Git/usr/bin/bash.exe): `bash` on Windows is WSL.")
        }
    }
    commandLine(listOf(bash ?: "bash", "validation/validate.sh") + extra)
}
