# Validation fixtures

Real-tool validation of the mutation controller on a small "Shop" project (Dart, Java, C#).
Spec and plan: `docs/conductor_tracks/mobile_mutationvalidation_20261122/`.

- `catalogue.json`: the single, language-neutral list of scenarios. A new scenario is added here first.
- `scenarios.schema.json`: shape of each fixture's `scenarios.json` manifest.
- `check.py` (stdlib only; tests in `test_check.py`): `compare`, `record`, `parity`.
  Run the tests from `mobile/app` with `python -m unittest tool/mutation/validation/test_check.py`.

## Unit name mapping (`check.py parity`)

A catalogue unit is a PascalCase name, optionally under directories (`nested/deep/Tax`).

| Adapter | File |
|---|---|
| `dart_mutant` | `lib/<dirs>/snake_case.dart` |
| `pit-maven`, `pit-gradle` | `src/main/java/shop/<dirs>/PascalCase.java` |
| `stryker-net` | `src/Shop/<Dirs>/PascalCase.cs` (directories capitalised) |

`parity` reads capabilities, commands and source globs from `core/src/main/resources/adapters/<adapter>.json`.
Source files are the fixture's git-tracked files, so stage new files before running it.
