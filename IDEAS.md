# Mutation Explorer: ideas

A backlog of ideas for the mutation testing controller / Mutation Explorer that are not in any
track's plan yet. When an idea becomes work, move it into a track's `spec.md` and delete it here.

Entry format: `- **Name** (source, date): what and why.`

## Deferred past v1

- **More adapters** (controller spec, Out of scope): Stryker.NET first (Rider has no mutation
  testing integration), then StrykerJS (spiked; reporter plugin or the MSP bridge), then mutmut.
- **"Own files only" folder runs** (controller spec, Out of scope): the controller expands a folder
  to its direct files and passes them as the comma-separated `${target}` (needs `fileTarget`).
  Stored as a subset run, so it never becomes the folder's last score or clears stale dots. Then
  remove the `nested` capability from the protocol.
- **Sampling with dart_mutant** (controller spec, Out of scope): blocked because `--sample` has no
  seed, and a sampled run never clears stale dots or removes learned links.
- **Per-run dialog configuration layer** (controller spec, Configuration).
- **MSP as a second transport** (controller spec, StrykerJS spike): a built-in bridge that turns
  MSP notifications into contract events and synthesises the report.
- **VS Code or CLI front-end** (controller spec, Out of scope): the contract keeps it possible.

## Considered and rejected

- **MSP as *the* contract** (controller spec, StrykerJS spike): MSP returns no final report, so
  history, `testFiles` and learned discovery would depend on a reassembled report.
- **Per-mutant incremental reuse, Stryker-incremental style** (staleness spec, Out of scope).
- **AST/format-normalised hashing** (staleness spec, Out of scope).
- **Debugging mutants** (controller spec, Out of scope).

## Inbox

<!-- New ideas go here. -->
