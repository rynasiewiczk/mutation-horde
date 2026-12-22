package pl.rynasiewicz.mutationtesting.integration

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * A fresh project directory per scenario. The path holds a space on purpose: it catches unquoted paths in the
 * wizard, the adapter launch and the reports. Never shared between scenarios (ADR 0007).
 */
object FixtureCopy {
    /** Built or developer-run state that must never leak from the source tree into a scenario. */
    private val SKIPPED = setOf("node_modules", "reports", ".stryker-tmp", "HISTORY.md", ".git")
    private val SKIPPED_SUFFIX = ".local.json"

    /** An empty project directory. */
    fun empty(name: String): Path = Files.createTempDirectory("mutation it $name ")

    /**
     * A copy of `src/testUi/fixtures/<fixture>` that is a git repository with one commit, so a scenario can
     * assert `git status --porcelain` is empty (cancel leaves no in-place mutation behind; git-ignored paths such as `.stryker-tmp/` and `reports/` are not seen, so check those separately).
     */
    fun of(fixture: String, fixturesDir: Path = defaultFixturesDir()): Path {
        val source = fixturesDir.resolve(fixture)
        require(Files.isDirectory(source)) { "fixture not found: $source" }
        val target = empty(fixture)
        Files.walk(source).use { paths ->
            paths.filter { p -> !isSkipped(source.relativize(p)) }.forEach { p ->
                val dest = target.resolve(source.relativize(p).toString())
                if (Files.isDirectory(p)) Files.createDirectories(dest) else Files.copy(p, dest, StandardCopyOption.REPLACE_EXISTING)
            }
        }
        Files.writeString(target.resolve(".gitignore"), "node_modules/\n.stryker-tmp/\n")
        git(target, "init", "-q")
        git(target, "add", "-A")
        git(target, "-c", "user.name=fixture", "-c", "user.email=fixture@example.invalid", "commit", "-q", "-m", "fixture")
        return target
    }

    /** `npm ci --ignore-scripts` in [dir]: exact lockfile versions, no lifecycle scripts of downloaded packages. */
    fun npmCi(dir: Path) {
        val npm = if (System.getProperty("os.name").startsWith("Windows")) "npm.cmd" else "npm"
        val process = ProcessBuilder(npm, "ci", "--ignore-scripts", "--no-audit", "--no-fund")
            .directory(dir.toFile()).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "npm ci failed in $dir: $output" }
    }

    /**
     * Turns [dir] into a pnpm project: `pnpm import` converts package-lock.json to pnpm-lock.yaml (it may read registry metadata), the npm
     * lockfile is removed, and the result is committed so the copy is clean again.
     */
    fun usePnpm(dir: Path) {
        val pnpm = if (System.getProperty("os.name").startsWith("Windows")) "pnpm.cmd" else "pnpm"
        val process = try {
            ProcessBuilder(pnpm, "import").directory(dir.toFile()).redirectErrorStream(true).start()
        } catch (e: java.io.IOException) {
            throw IllegalStateException("pnpm is not installed or not on PATH; the pnpm scenario needs it (npm i -g pnpm): ${e.message}", e)
        }
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "pnpm import failed in $dir: $output" }
        Files.delete(dir.resolve("package-lock.json"))
        git(dir, "add", "-A")
        git(dir, "-c", "user.name=fixture", "-c", "user.email=fixture@example.invalid", "commit", "-q", "-m", "pnpm")
    }

    /** `npm test` in [dir]; the exit code and output. */
    fun npmTest(dir: Path): Pair<Int, String> {
        val npm = if (System.getProperty("os.name").startsWith("Windows")) "npm.cmd" else "npm"
        val process = ProcessBuilder(npm, "test").directory(dir.toFile()).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        return process.waitFor() to output
    }

    /** Commits everything in [dir] (except git-ignored paths such as `reports/`) so a later `git status` shows only what a scenario changes. */
    fun commitAll(dir: Path, message: String = "baseline") {
        git(dir, "add", "-A")
        git(dir, "-c", "user.name=fixture", "-c", "user.email=fixture@example.invalid", "commit", "-q", "--allow-empty", "-m", message)
    }

    /** `git status --porcelain` of [dir]; empty means clean. */
    fun gitStatus(dir: Path): String = git(dir, "status", "--porcelain")

    fun delete(dir: Path) {
        Files.walk(dir).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach {
                // Git marks object files read-only; Windows refuses to delete those.
                it.toFile().setWritable(true)
                Files.deleteIfExists(it)
            } }
    }

    private fun isSkipped(relative: Path): Boolean =
        relative.any { it.toString() in SKIPPED } || relative.fileName?.toString()?.endsWith(SKIPPED_SUFFIX) == true

    private fun defaultFixturesDir(): Path =
        Path.of(requireNotNull(System.getProperty("integration.fixtures.dir")) { "integration.fixtures.dir not set" })

    private fun git(dir: Path, vararg args: String): String {
        val process = ProcessBuilder(listOf("git") + args).directory(dir.toFile()).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "git ${args.joinToString(" ")} failed in $dir: $output" }
        return output
    }
}
