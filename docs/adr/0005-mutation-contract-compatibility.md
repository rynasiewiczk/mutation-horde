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
- **Report schemaVersion follows the pin.** The plugin accepts whatever the pinned
  `mutation-testing-report-schema` validates (currently 1–2). Moving to a new schema package ships in a plugin
  release, with no compatibility window of its own.

### History

- **Format: additive within a version, migrated on load.** The `keyVersion` re-keying is the general mechanism for
  the whole `HistoryEntry`. An entry from a newer plugin is skipped with one notice instead of being refused.
- **Unmigratable entries are discarded with a notice** that a fresh baseline was taken. The plugin never keeps two
  formats readable.
- **An adapter or tool version change resets the baseline.** The run fingerprint already blocks reuse. The Newly
  survived delta also skips runs from before the change and shows "baseline reset: adapter X a → b", because
  changed ids or mutator names would make the mutants look new, or wrongly look newly survived.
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
