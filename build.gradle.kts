// Plugin versions are declared once here; the subprojects apply the plugins without a version.
plugins {
    kotlin("jvm") version "2.3.20" apply false
    id("org.jetbrains.intellij.platform") version "2.18.1" apply false
}

// Manual validation run against the real tools (ADR 0027). Deliberately not a dependency of check or test:
// it takes minutes and needs dart, flutter, mvn and dotnet. Pass options with -PvalidationArgs="--adapter dart_mutant".
// VALIDATE_BASH names the bash to use when `bash` on PATH is not Git Bash (as on Windows with WSL). Set it on Windows, where `bash` resolves to WSL.
tasks.register<Exec>("validationTest") {
    group = "verification"
    description = "Runs validation/validate.sh against the fixtures; exit 1 (a scenario failed) or 2 (setup error) fails the build."
    dependsOn(":cli:installDist")
    workingDir = projectDir
    val extra = (findProperty("validationArgs") as String?)?.split(' ')?.filter { it.isNotEmpty() }.orEmpty()
    commandLine(listOf(System.getenv("VALIDATE_BASH") ?: "bash", "validation/validate.sh") + extra)
}
