# StrykerJS 10.1.1 events reporter evidence

- Command (cwd = spikes/strykerjs, command runner): `node <fixture>/node_modules/@stryker-mutator/core/bin/stryker.js run stryker.10.1.1.config.json`
- Stryker 10.1.1 taken from the fixture's install (adapters/strykerjs/test/fixture); the spike's own node_modules still holds 9.6.1 and was not reinstalled.
- Plugin loaded by absolute path outside node_modules (see stryker.10.1.1.config.json). It is import-free (plain `{kind:'Reporter',name,injectableClass}`), because an outside-node_modules file cannot resolve `@stryker-mutator/api`.
- Result (verify-result.json): 32 report mutants, 32 mutantTested events, 0 mutantStarted, first planReady, last runFinished, no problems. Paths are workspace-relative with `/`.
- TypeScript is pinned to 6.0.3 in the fixture: TypeScript 7 breaks StrykerJS 10.1.1 (TSConfigPreprocessor: ts.parseConfigFileTextToJson is not a function).
- Not covered: `warning` events (Stryker warnings go to the logger, not a reporter hook); `// Stryker disable` ignores and audit.
