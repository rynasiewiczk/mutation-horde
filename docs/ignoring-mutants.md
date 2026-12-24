# Ignoring mutants

Some mutants are not worth killing (a log line, a `dispose()` call with no observable effect).
Ignore them, with a reason, instead of letting them drag the score. An ignored mutant is not
tested. It reports as `Ignored`, with the reason and the rule or marker that matched, and it
counts in `Mutants` but never in the score.

**Rules file:** `mutation-ignore.json` in the workspace root. Each rule has
`path` (a glob) **or** `call` (a method pattern), optional `mutators`, and a required `reason`:

```json
{
  "rules": [
    { "path": "lib/l10n/**", "reason": "generated translations" },
    { "call": "*.dispose", "mutators": ["*→"], "reason": "dispose has no observable effect" }
  ]
}
```

- `call`: `dispose` matches the method on any target, or on none. `*.dispose` needs a target. It
  covers every mutant inside the innermost expression statement, return statement or arrow body
  that calls it, never a whole block, `if`, `for` or `while`.
- `mutators`: globs over the diff text `original→replacement`, widened to whole tokens, e.g.
  `<→<=`, `true→false`, `*→` (any deletion). Empty means any mutant.

**Inline marker:** a comment on its own line covers the next code line:

```dart
// mutation-ignore next-line <→<= : boundary is irrelevant here
return a < b;
```

The mutator list is optional (`// mutation-ignore next-line : reason`). A mutant is covered when
its edit starts on that line. Stacked markers all apply to the next code line, and the first one
listed wins. A marker inside a string or block comment, or after code on the same line, is not a
marker. In the Mutation Explorer, right-click a survivor and choose **Ignore…** to insert one.

A rule or marker without a reason is invalid: the run warns and does not apply it. Each run also
warns about every **stale ignore**, one that matched no mutant in the files it covered. Warnings
never fail a run. They show in the run console and under the Explorer's Survivors pane. Editing
the rules file marks results outdated.

**Audit run:** the Explorer's **Audit Ignores** button runs the selection with every ignored mutant
tested. A mutant that is killed even though an ignore covers it gets the reason
`ignore <source> no longer needed`. One that survives keeps `Survived`, with
`ignore <source> still needed`. The Survivors pane lists the ignores that are no longer needed.
An audit run never becomes the shown score. It does not count for staleness or run-to-run
changes, and its HISTORY.md row says `yes` in the Audit column (rows written before the column carry `[audit]` in Extra args). The controller asks for audit
mode with `MUTATION_AUDIT=1`, and only for adapters with the `audit` capability.
