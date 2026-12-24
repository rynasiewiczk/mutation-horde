<p align="center">
  <img src="ui/src/main/resources/META-INF/pluginIcon.svg" width="96" alt="">
</p>

<h1 align="center">Mutation Horde</h1>

<p align="center">
  <b>See which bugs your tests would miss, right in your JetBrains IDE and in CI.</b><br>
  Java · Kotlin · JavaScript · TypeScript · Dart/Flutter · C#
</p>

<p align="center">
  <a href="#getting-started">Getting started</a> ·
  <a href="docs/ci.md">Use in CI</a> ·
  <a href="#supported-tools">Supported tools</a> ·
  <a href="CHANGELOG.md">Changelog</a>
</p>

<!-- TODO(media): hero GIF — "the Run window filling live" from docs/marketplace-listing.md, Media item 2 -->
<p align="center"><img src="docs/images/run-window.gif" width="800" alt="A mutation run filling the Run window live"></p>

---

## Why mutation testing?

Code coverage tells you which lines your tests *ran*. It does not tell you whether the tests would *notice* if
those lines were wrong.

Mutation testing checks exactly that. It makes small deliberate changes to your code, called **mutants**
(`<` becomes `<=`, `true` becomes `false`, a call is removed), and runs your tests against each one:

- **Killed**: a test failed. Good, your tests caught the change.
- **Survived**: every test still passed. That's a gap: a real bug in that spot would go unnoticed.

The **mutation score** is the share of mutants your tests killed.

Mutation Horde doesn't do the mutating itself. It runs the established tool for your language (PIT, StrykerJS,
Stryker.NET, dart_mutant) and gives all of them one interface: in the IDE and in CI.

## Features

- **Setup wizard.** Detects your projects, checks that the tools are installed and writes the configuration.
- **Live results** in the Run window as each mutant is tested.
- **Survivors in the editor.** Surviving mutants are highlighted on the line they changed.
- **Mutation Explorer.** A score per folder, how it changed since the last run, and which results are outdated
  after you edit code.
- **Fast reruns.** Run only what changed, or rerun a single survivor after you add a test.
- **CI gates.** Fail a build on a low score, on new survivors in a pull request, or on a drop against a baseline.
- **Ignore with a reason.** Exclude mutants that aren't worth killing, without hiding them.
- **Open CI reports** (Stryker JSON) in the IDE, and export a stored run as an offline HTML report.
- **Copy as Prompt.** The survivors of a file or folder, ready to paste into an AI assistant.

<!-- TODO(media): screenshots — survivor in the editor, Mutation Explorer (Media items 1 and 3) -->

## Getting started

**1. Install the plugin.** In your IDE, open *Settings > Plugins > Marketplace*, search for **Mutation Horde** and
install it. No restart needed.

**2. Run the setup wizard.** Choose *Tools > Set Up Mutation Testing...*. It finds your projects, checks the
prerequisites and writes two files to your project root:

| File | Commit it? | Holds |
|---|---|---|
| `.mutation-controller.json` | Yes | The shared configuration |
| `.mutation-controller.local.json` | No (added to `.gitignore`) | Machine paths and the number of parallel jobs |

**3. Run it.** In the Project view, right-click a source file or folder and choose *Run 'Mutate &lt;path&gt;'*.

**4. Read the results.**

- The **Run window** lists every mutant as it is tested.
- **Survivors are highlighted in the editor.** Write a test that fails for that change, then rerun.
- The **Mutation Explorer** tool window (right side) shows the score per folder.

> [!TIP]
> Start with one small folder. A mutation run executes your tests once per mutant, so a whole project can take a
> while.

Settings live under *Settings > Tools > Mutation Settings*. Every configuration key is listed in the
[configuration reference](docs/config-reference.md).

## Supported tools

| Language | Mutation tool | Build tool | IDE | Results |
|---|---|---|---|---|
| Java, Kotlin | [PIT](adapters/pit/README.md) 1.30.x | Gradle, Maven 3.9+ | IntelliJ IDEA, Android Studio | Live |
| JavaScript, TypeScript | [StrykerJS](adapters/strykerjs/README.md) 10.x | npm (Node 22+) | WebStorm, IntelliJ IDEA Ultimate | Live |
| Dart, Flutter | [dart_mutant](adapters/dart_mutant/README.md) 0.5.1 | Flutter | IntelliJ IDEA, Android Studio | Live |
| C# | [Stryker.NET](adapters/stryker_net/README.md) 5.x | .NET SDK 10+ | Rider | At the end of the run |

Each tool is connected through an **adapter**. The wizard includes all four. Each adapter's README lists the tool's
known limitations. To connect another tool, see [Writing an adapter](docs/adapter-authoring.md).

## Requirements

- An IntelliJ-based IDE 2025.3 or newer. By language: Java/Kotlin and Dart/Flutter in IntelliJ IDEA or Android Studio;
  JavaScript/TypeScript in WebStorm or IntelliJ IDEA Ultimate; C# in Rider (scores in the Mutation Explorer).
- Java/Kotlin: PIT 1.30.x, with Gradle or Maven >= 3.9.
- Dart/Flutter: dart_mutant 0.5.1 with Flutter.
- C#: Stryker.NET 5.x with .NET SDK 10 or newer.
- JavaScript/TypeScript: StrykerJS 10.x installed in the project, Node >= 22, plus a vitest, jest or mocha runner
  plugin for per-test data.
- Tested on Windows, Linux and macOS (Apple silicon).

## Use in CI

The `mutation-controller` command line runs the same configuration without an IDE and fails the build when a gate
is not met:

```bash
# Fail when the mutation score of lib/ is below 70%
mutation-controller run --workspace app --target lib --break 70

# In a pull request: fail on any surviving mutant on the changed lines
mutation-controller run --workspace app --target lib --since origin/main --max-survivors 0
```

| Exit code | Meaning |
|---|---|
| `0` | Passed, or no gate set |
| `2` | Score below the threshold, or too many survivors on the changed lines |
| `3` | No score (for example, only tests changed and none could be mapped to source) |
| `5` | Regression against a baseline run |

The full guide covers every flag and exit code, pull request runs, baselines and reusing results:
**[docs/ci.md](docs/ci.md)**.

## Ignoring mutants

Some mutants are not worth killing, such as a log line. Ignore them with a reason, in the IDE
(right-click a survivor > **Ignore...**) or with a comment:

```dart
// mutation-ignore next-line <→<= : boundary is irrelevant here
return a < b;
```

An ignored mutant doesn't count in the score, and every run warns about ignores that no longer match. Rules files,
patterns and audit runs: **[docs/ignoring-mutants.md](docs/ignoring-mutants.md)**.

## Privacy

The plugin sends no telemetry and makes no network calls of its own. The build tools it runs (Gradle, Maven, npm,
dotnet, dart) may download dependencies as they always do.

## Documentation

| | |
|---|---|
| [CI guide](docs/ci.md) | Every CLI flag, gate and exit code; pull request runs; reusing results |
| [Ignoring mutants](docs/ignoring-mutants.md) | Rules files, inline markers, audit runs |
| [Configuration reference](docs/config-reference.md) | Every key of `.mutation-controller.json` |
| [Glossary](CONTEXT.md) | What Workspace, Outdated, Diff run, Ratchet and the other terms mean |
| [Writing an adapter](docs/adapter-authoring.md) | Connect another mutation tool |
| [Known issues](docs/known-issues.md) | Open gaps in the controller |

## Contributing

Building from source, the repository layout, the test suites and the design record are in
[CONTRIBUTING.md](CONTRIBUTING.md).

## License

[Apache-2.0](LICENSE)
