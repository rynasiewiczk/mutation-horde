# Marketplace listing

The JetBrains Marketplace fields that do not live in `plugin.xml` (release spec 21), entered in the Marketplace UI at
the first upload (Phase 7) and reviewed each release. The description, the card summary and the change notes come
from `ui/src/main/resources/META-INF/plugin.xml` and `CHANGELOG.md` at build time. `ListingTest` checks this file and
the description.

## Tags

- Testing
- Code Quality
- C#
- Maven
- Tools Integration
- Mobile
- JavaScript
- TypeScript

Any tag the Marketplace lacks goes into the post-launch tag request (`RELEASING.md`), together with Java, Kotlin and
Dart.

## URLs

Each must be public and reachable when it is entered: the repository public, its issues enabled, the tag pushed.
`vX.Y.Z` is the release's tag.

| Field | URL |
|---|---|
| Source | <https://github.com/rynasiewiczk/mutation-horde> |
| Issues | <https://github.com/rynasiewiczk/mutation-horde/issues> |
| Documentation | <https://github.com/rynasiewiczk/mutation-horde/blob/vX.Y.Z/README.md> |
| License | <https://github.com/rynasiewiczk/mutation-horde/blob/vX.Y.Z/LICENSE> |
| Getting Started | <https://github.com/rynasiewiczk/mutation-horde/blob/vX.Y.Z/README.md#getting-started> |

## Minimum IDE

The listing states IDE 2025.3 or newer (Requirements in the description). A `sinceBuild` raise changes that line in the
same release as its changelog Platform support entry.

## Media

Five stills of at least 1200x760 plus one GIF, light theme, short captions, a synthetic sample project, no real
paths, user names or Git authors, in this order (Phase 6 task "Screenshots and GIF"):

1. A survivor highlighted in the editor (Java, IntelliJ IDEA).
2. The Run window filling live (the GIF).
3. The Mutation Explorer.
4. The setup wizard.
5. A CI report opened as a run.

Spread across Java in IntelliJ IDEA, Dart in Android Studio, TypeScript in WebStorm and C# in Rider (end-of-run mode).
