# Mutation testing controller

The IDE plugin that runs mutation tools through adapters and shows their results in the Mutation
Explorer. A separate context from Photomatch (repo-root `CONTEXT.md`).

## Language

### Setup

**Workspace**:
One root folder in the project mutated by one adapter, with its own sources, tests and settings.
_Avoid_: Module, project, target

**Adapter**:
The program that drives one mutation tool through the controller's protocol.
_Avoid_: Plugin, runner, driver

**Adapter descriptor**:
The data that tells the Configuration wizard how to detect, check, install and configure one
adapter.
_Avoid_: Adapter manifest, preset (a preset is test naming only)

**Configuration wizard**:
The guided flow that writes a project's controller configuration files. It holds no state of its
own: the files are the only source of truth.
_Avoid_: Setup assistant, onboarding
