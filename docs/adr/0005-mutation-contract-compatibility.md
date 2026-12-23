---
status: accepted
---

# Contract compatibility policy

## Context

Once the plugin is public, third-party adapters and checked-in config files exist outside our control. Accepting
only the current `protocolVersion` would break every adapter the day a new protocol version ships. History is
different: it is a local cache, not a contract with third parties.

## Decision

### Adapter protocol, config and report

- **protocolVersion: N/N-1.** A plugin release supports the current protocol and the previous one. An N-1 adapter
  runs, with a deprecation notice. Support for N-1 ends when N+1 ships.
- **Additive-only within a version.** Within one protocolVersion, a change may only add optional fields or
  messages. Removing something or changing its meaning requires a bump. Both sides ignore unknown fields.
- **Old configVersion: migrate, never silently rewrite.** An older config is migrated in memory. The plugin offers
  to rewrite the file and shows the diff first, because the file is checked into the user's repo.
- **Newer than known: refuse.** A newer configVersion, or an adapter declaring a newer protocol, is refused with an
  "update the plugin to X" message. There is no best-effort read.
- **Published schemas: one contract major per change.** The protocol and config schemas are published at
  `.../schema/<name>/v<N>.json`, that URL being their `$id`. The major N is numbered apart from `protocolVersion` and
  `configVersion` (v1 covers versions 1 and 2 of both). A published major never changes: any edit to the bundled
  schema, an additive field or a description included, is published as N+1 beside the old ones, and the plugin
  bundles the newest.
- **Report schemaVersion follows the pin.** The plugin accepts whatever the pinned
  `mutation-testing-report-schema` validates (currently 1–2). Moving to a new schema package ships in a plugin
  release, with no compatibility window of its own.

### History

- **Format: additive within a version, migrated on load.** The `keyVersion` re-keying is the general mechanism for
  the whole `HistoryEntry`. An entry from a newer plugin is skipped with one notice instead of being refused.
- **Unmigratable entries are discarded with a notice** that a fresh baseline was taken. The plugin never keeps two
  formats readable.
- **A version change resets the baseline as far as ids can change.** The Newly survived delta stops at a run from
  before a tool version change, any version change of an adapter without `stableIds`, or a major version change of a
  `stableIds` adapter, and shows "baseline reset: adapter X a → b", because changed ids or mutator names would make
  the mutants look new, or wrongly look newly survived. A minor change of a `stableIds` adapter keeps the delta (its
  ids are promised stable within the major). The run fingerprint refuses reuse on any adapter or tool version change.
- **Stable ids are an adapter promise.** An adapter that declares `stableIds` keeps ids and mutator names stable
  within its major version. A rename is breaking for the adapter, not a protocol bump.
- **Learned `killedBy`/`coveredBy` links survive version changes.** They are test paths, not mutant ids, and the
  next run's coverage replaces them.

## Considered

- **Exact protocol match:** rejected; every protocol bump would break the whole ecosystem.
- **Supporting every protocol forever:** rejected; the plugin would carry dead code without bound.
- **Refusing old configs, or reading them forever without migration:** rejected; the first breaks users' repos and
  the second makes the config format impossible to evolve.

## Consequences

- Tests cover an N-1 adapter, config migration, refusing a newer version, skipping the delta across a version
  change and discarding an unmigratable entry.
- `docs/adapter-authoring.md` states the additive-only rule, the N/N-1 window and the stable-id promise.
