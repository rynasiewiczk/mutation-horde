# pit-listener

PIT plugin that streams mutation results to the controller (`CONTROLLER_EVENTS` output format)
and provides the `Describe` entry point the descriptors call.

## How users get it

Users install nothing. The plugin bundles a reproducible prebuilt jar (`lib/pit-listener-<v>.jar`, checked by
`./gradlew check`: two builds must hash the same) and a one-jar Maven repository (`m2/`). Gradle gets it from
`../listener.init.gradle` passed with `-I`; Maven gets it from `-Dmaven.repo.local.tail=<adapterDir>/m2`. Neither
writes to `~/.m2`. See `../README.md`.

## Local install for development - do not delete

This repository's own PIT runs still resolve the listener from the **local Maven repository**
(`validation/jvm/pom.xml` when run without the bundled tail, and any build that names the coordinates
`pl.rynasiewicz.mutationtesting:pit-listener:1.1.4`):

```
~/.m2/repository/pl/rynasiewicz/mutationtesting/pit-listener/1.1.4/
```

Deleting that folder breaks those runs (dependency resolution fails). Re-running the install below only refreshes it.

## Install / refresh

From this directory:

```bash
./gradlew publishToMavenLocal
```

Run it after changing anything under `src/`, so PIT runs pick up the new listener.
