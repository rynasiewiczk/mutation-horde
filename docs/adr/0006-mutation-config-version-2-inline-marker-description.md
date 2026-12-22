---
status: accepted
---

# configVersion 2 carries an inline marker description

## Context

ADR 0001 keeps tool knowledge in adapters and config, not in core. With only a closed `ignoreMarkerDialect` enum
(`pit`, `stryker`, `stryker-js`, `mutation-ignore`), every new comment syntax would be a core change. Letting a
descriptor or config describe its own marker (comment prefix, how the filter is joined to the reason, forbidden
characters, where the filter comes from) removes those branches. That is a new key in checked-in config and
descriptors. Older plugins reject unknown config and descriptor fields (`ConfigJson` fails on unknown properties,
both schemas set `additionalProperties: false`), so under ADR 0005 the key is not additive.

## Decision

- **`configVersion` 2 is the first to allow an inline marker description** (`ignoreMarker`) in a config or an
  adapter descriptor, beside the `ignoreMarkerDialect` short-hand. The schemas' `configVersion` const,
  `ConfigVersionGuard.CURRENT` and the descriptor schema move together; a test pins that they agree.
- **The short-hand stays.** `ignoreMarkerDialect: "pit" | "stryker" | "stryker-js" | "mutation-ignore"` keeps
  working at version 2 and maps in memory to a built-in description; the bundled descriptors produce the same
  comments as before.
- **Version 1 migrates in memory with identical behaviour.** A version 1 config or descriptor has no inline
  description, so migration changes no value. Per ADR 0005 the plugin never rewrites the file silently: it offers
  the rewrite to version 2 and shows the diff first (`ConfigVersionGuard.Decision.Allowed.migratedFrom`). Opening a
  config does not bump it; only an explicit rewrite does.
- **A plugin that knows only version 1 refuses a version 2 file** with the "update the plugin" message (ADR 0005).
- **`ignoreMarker` needs version 2 and replaces the short-hand.** A version 1 config carrying `ignoreMarker` is a
  validation error. Setting both `ignoreMarker` and `ignoreMarkerDialect` is an error in a config and in a
  descriptor.
- **The report field is separate.** The adapter-supplied `ignoreMarkerFilter` on each mutant is an optional,
  additive report field and needs no version bump (ADR 0005). A reader without it treats the mutant as having no
  filter.
- **The description's fields are defined by the schema**, the one place the shape is written down; this ADR fixes
  only the versioning contract.

## Considered

- **Inline description with no bump (additive):** rejected. An older plugin would fail on the unknown key with a
  parse error rather than the "update the plugin" message, which breaks ADR 0005.
- **Keep the closed enum and add a value per new adapter:** rejected. Each new comment syntax would be a core
  change, which ADR 0001 rules out.
- **Keep the description internal to core (no config surface):** rejected. A third-party adapter could not
  describe its marker.

## Consequences

- Tests cover migration of a version 1 config and descriptor with identical behaviour, refusing a newer config,
  and the two schemas agreeing with `ConfigVersionGuard.CURRENT`.
- `docs/adapter-authoring.md` states that an inline marker description needs `configVersion` 2.
- Once the contract is published (schemas and the adapter contract tests), a change of this kind is a contract
  version bump.
