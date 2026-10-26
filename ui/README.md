# Dart Mutation Testing plugin

An Android Studio plugin (id `pl.rynasiewicz.mutationtesting`) that drives
[`../run.sh`](../README.md) from a tool window: browse `lib/` folders and their related
tests, start a mutation run or a plain `flutter test`, and open surviving mutants at
their line. It is distributed only as a zip for *Install Plugin from Disk*.

## Requirements

- Windows with Git Bash (`run.sh` and every command run through it).
- Android Studio on platform 262 or newer. The build compiles against the local
  install and uses its bundled JBR (Java 25) as the toolchain.
- `dart_mutant` and `flutter` on Git Bash's PATH, as for `run.sh` itself.

## Build

```bash
cd tool/mutation/ui
./gradlew test          # unit tests
./gradlew buildPlugin   # zip in build/distributions/
```

`gradle.properties` points at `D:/Programs/JetBrains/Android Studio`. If yours is
elsewhere, override both properties in `~/.gradle/gradle.properties` rather than
editing the committed file:

```properties
androidStudioPath=C:/Program Files/Android/Android Studio
org.gradle.java.installations.paths=C:/Program Files/Android/Android Studio/jbr
```

`-PandroidStudioPath=...` works for one build.

## Install

1. *Settings > Plugins >* gear icon *> Install Plugin from Disk...*
2. Pick `build/distributions/<name>-<version>.zip`.
3. Restart Android Studio.

The **Mutation Testing** tool window appears on the right. To update, run `./gradlew buildPlugin`
and press **Update Plugin** on the tool window's toolbar: it installs the *Plugin zip* (by default
the newest zip in `build/distributions`) and asks whether to restart. Installing the new zip
from disk also works.

**Build and Update Plugin**, next to it, runs `./gradlew buildPlugin` in the console first and,
if the build succeeds, installs the newest zip it produced the same way.

## Settings

*Settings > Tools > Dart Mutation Testing*, or the gear button on the tool window's toolbar. Relative paths resolve against the app
root; absolute paths are accepted. *Reset to Defaults* restores every field.

| Field | Scope | Default |
|---|---|---|
| Git Bash | IDE | `C:\Program Files\Git\bin\bash.exe` |
| dart_mutant | IDE | `dart_mutant` (looked up on PATH) |
| Plugin zip | IDE | empty (newest zip in `<app root>/tool/mutation/ui/build/distributions`) |
| App root | project | `<project>/mobile/app` |
| Run script | project | `tool/mutation/run.sh` |
| Reports folder | project | `mutation-reports/runs` |
| History file | project | `tool/mutation/HISTORY.md` |
| Recursive by default | project | on |
| Default sample | project | 30 (empty = all mutants) |
| Timeout (s) | project | `120` |

Project settings live in `.idea/workspace.xml`, so they are never committed.

## Use

- The tree loads when the tool window opens, after every run, and on *Refresh*. It
  runs `dart run tool/mutation/tree.dart`, so the first load after a `pub get` can be
  slow.
- Each folder shows its last run (date, score, killed / survived, sampled). Expand it
  for its related tests; untick any you want left out. A folder's own checkbox ticks or
  unticks every test under it.
- Right-click a folder or test for the run actions (also on the toolbar). Double-click
  a test to run just that file. Each row also has inline `Mutate` / `Test` buttons.
- *Run Mutation Testing* on a folder asks for nested folders on/off and a sample size,
  then passes the ticked tests as `--tests`.
- *Run Tests* runs `flutter test` on the selected test, or on a folder's ticked tests.
  Each test then shows its result icon (running, passed, failed), as in the IDE's test
  runner; a folder shows the worst of its tests. Results last until the IDE closes.
- After a mutation run, its folder and the tests it used get a dot: green when the run
  finished with no survivors, red when it failed or left survivors, blue once the folder's
  `lib/` Dart files or those tests change on disk after it. A folder with no run of its own
  shows the worst dot beneath it (red, then blue, then green). Dots last until the IDE closes.
- *Copy for Claude* (toolbar or right-click) copies the selected folder's last run, ticked
  tests and survivors as a prompt to paste into Claude Code. Claude can also read the tree
  itself through the `mutation-status` skill (`mobile/app/.claude/skills/`).
- Only one run at a time. *Cancel Run* kills bash, dart_mutant and flutter test.
- The *Survivors* tab lists the selected folder's latest surviving mutants by file;
  selecting a mutant (or file) shows its full text in the right-hand pane, as in Rider's
  test runner; double-click or Enter opens it at its line.

## Troubleshooting

| Symptom | Fix |
|---|---|
| `App root not found` / `Run script not found` with an *Open settings* link | Set the path; the default assumes the project is opened at the repo root. |
| `Reports folder's parent not found` / `History file's folder not found` | Only the parent must exist; `run.sh` creates the rest. |
| `Could not start Git Bash` | Fix the Git Bash path in settings. |
| `tree.dart exited with N: ...` | Run `dart run tool/mutation/tree.dart` from `mobile/app` and fix what it prints (usually a missing `flutter pub get`). |
| `tree.dart timed out` | Run `flutter pub get` once from a terminal, then *Refresh*. |
| `A run is already in progress.` | Wait, or *Cancel Run*. |
| `No ticked tests cover <folder>'s own files.` | Tick at least one test, or run with nested folders on. |
| Build fails resolving the platform or a Java 25 toolchain | `androidStudioPath` / `org.gradle.java.installations.paths` point at the wrong install; see *Build*. |
| A run leaves `lib/` files modified | dart_mutant mutates in place; a killed IDE can strand a mutant. `git diff lib/` and restore it. |
