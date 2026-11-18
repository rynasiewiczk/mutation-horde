# pit-listener

PIT plugin that streams mutation results to the controller (`CONTROLLER_EVENTS` output format)
and provides the `Describe` entry point the descriptors call.

## Required local install — do not delete

PIT projects resolve this listener from the **local Maven repository**:

```
~/.m2/repository/pl/rynasiewicz/mutationtesting/pit-listener/1.0.0/
```

It is referenced as `pl.rynasiewicz.mutationtesting:pit-listener:1.0.0` by
`core/src/main/resources/adapters/pit-gradle.json`, `pit-maven.json`,
`adapters/pit/presets/gradle/build.gradle.kts` and `adapters/pit/presets/maven/pom.xml`.
Deleting that folder breaks every PIT mutation run (dependency resolution fails).

It is not a stray build artifact. Re-running the install below only refreshes it.

## Install / refresh

From this directory:

```bash
./gradlew publishToMavenLocal
```

Run it after changing anything under `src/`, so PIT runs pick up the new listener.
