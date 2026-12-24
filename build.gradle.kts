import org.jetbrains.intellij.platform.gradle.extensions.IntelliJPlatformDependenciesExtension
import org.jetbrains.intellij.platform.gradle.extensions.IntelliJPlatformExtension
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.FailureLevel

// Plugin versions are declared once here; the subprojects apply the plugins without a version.
plugins {
    kotlin("jvm") version "2.3.20" apply false
    id("org.jetbrains.intellij.platform") version "2.20.1" apply false
    // Renders CHANGELOG.md into <change-notes> (release spec 18; an approved dependency).
    id("org.jetbrains.changelog") version "2.5.0" apply false
}

// Plugin Verifier (release spec 8-10), the same for every project that applies the platform plugin: the plugin in
// ui/ and the NOT_DYNAMIC fixture in ui/verifier-fixture. Explicit Verifier version, never the latest.
// -PverifierIde=<type>-<version> (IU-2025.3, PS-263.7307.215): the one IDE to verify; CI runs one job per IDE.
// -PverifierTier=pr|release: the failureLevel; pr when absent. Other categories are reported, never fail.
// -PverifierIgnoredProblems=<file>: an ignored-problems template; ${pluginId} becomes the id in the plugin's
// plugin.xml, so no entry spells the id out (spec 1, 11).
val pluginVerifierVersion = "1.411"
val IGNORED_PROBLEMS = "pluginVerifier/ignored-problems.txt"
val failOnPr = listOf(
    FailureLevel.COMPATIBILITY_PROBLEMS,
    FailureLevel.INTERNAL_API_USAGES,
    FailureLevel.OVERRIDE_ONLY_API_USAGES,
    FailureLevel.NON_EXTENDABLE_API_USAGES,
    FailureLevel.INVALID_PLUGIN,
    FailureLevel.NOT_DYNAMIC,
    FailureLevel.MISSING_DEPENDENCIES,
)
val failOnRelease = failOnPr + listOf(
    FailureLevel.SCHEDULED_FOR_REMOVAL_API_USAGES,
    FailureLevel.PLUGIN_STRUCTURE_WARNINGS,
)

subprojects {
    pluginManager.withPlugin("org.jetbrains.intellij.platform") {
        val verifierIde = providers.gradleProperty("verifierIde")
        val tier = providers.gradleProperty("verifierTier").orElse("pr")
        val ignoredTemplate = providers.gradleProperty("verifierIgnoredProblems").map { rootProject.file(it) }

        (dependencies as ExtensionAware).extensions.getByType<IntelliJPlatformDependenciesExtension>()
            .pluginVerifier(pluginVerifierVersion)

        val ignoredProblems = tasks.register("verifierIgnoredProblems") {
            description = "Writes the ignored-problems file for verifyPlugin, the plugin id put in from plugin.xml."
            val template = ignoredTemplate
            val pluginXml = layout.projectDirectory.file("src/main/resources/META-INF/plugin.xml")
            val output = layout.buildDirectory.file(IGNORED_PROBLEMS)
            onlyIf { template.isPresent }
            inputs.files(template, pluginXml)
            outputs.file(output)
            doLast {
                val id = Regex("<id>\\s*([^<\\s]+)\\s*</id>").find(pluginXml.asFile.readText())?.groupValues?.get(1)
                    ?: throw GradleException("No <id> in ${pluginXml.asFile}")
                output.get().asFile.writeText(template.get().readText().replace("\${pluginId}", id))
            }
        }

        extensions.getByType<IntelliJPlatformExtension>().pluginVerification {
            ides { create(verifierIde.map { listOf(it) }.orElse(emptyList())) }
            failureLevel.set(tier.map {
                when (it) {
                    "pr" -> failOnPr
                    "release" -> failOnRelease
                    else -> throw GradleException("verifierTier is pr or release, not '$it'")
                }
            })
            ignoredProblemsFile.set(ignoredTemplate.flatMap { layout.buildDirectory.file(IGNORED_PROBLEMS) })
        }

        tasks.named("verifyPlugin") {
            dependsOn(ignoredProblems)
            doFirst {
                if (!verifierIde.isPresent) {
                    throw GradleException("Set the IDE to verify: -PverifierIde=<type>-<version>, for example IU-2025.3.")
                }
            }
        }
    }
}
// The adapter contract tests of core and ui (`adapterContractTest`), configured alike (release spec 12-14):
// -PcontractAdapters=pit,strykerjs   the adapter families the run covers (ContractGate); all when absent.
// -PrequireTools=true                a missing tool fails instead of skipping.
// -PexpectToolVersions=pitest=1.30.0,...  describe must report these tool versions.
// -PpitestVersion=1.30.0             the PIT the Gradle preset and the Maven fixtures run (Maven 3.9+ reads MAVEN_ARGS).
// -PstrykerNetVersion=5.0.0          the Stryker.NET the contract test's tool manifest installs.
// Every describe checked goes to build/contract/describe.log (`<tool>=<version>`), emptied before each run.
subprojects {
    tasks.withType<Test>().matching { it.name == "adapterContractTest" }.configureEach {
        fun prop(name: String) = providers.gradleProperty(name).orNull
        systemProperty("mutation.adapters", prop("contractAdapters") ?: "")
        systemProperty("mutation.requireTools", prop("requireTools") ?: "false")
        systemProperty("mutation.expectToolVersions", prop("expectToolVersions") ?: "")
        systemProperty("mutation.strykerNetVersion", prop("strykerNetVersion") ?: "")
        prop("pitestVersion")?.let {
            environment("ORG_GRADLE_PROJECT_pitestVersion", it)
            environment("MAVEN_ARGS", "-DpitestVersion=$it")
        }
        val describeLog = layout.buildDirectory.file("contract/describe.log")
        systemProperty("mutation.describeLog", describeLog.get().asFile.path)
        doFirst { describeLog.get().asFile.delete() }
    }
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
