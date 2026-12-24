---
description: Compatibility and deprecation rules for public APIs, configuration, modules, and build tools
---

# Compatibility policy

This policy applies to stable releases. Snapshots can change between builds.

Before upgrading, check the [supported tool versions](../guide/getting-started#compatibility) and the [changelog](./changelog). See the [security policy](https://github.com/vaxcer/vaxcer/blob/main/SECURITY.md) for versions that receive security support.

## Changes by release type

Source compatibility means the same code still compiles. Binary compatibility means an already compiled application can link to the classes and methods in the new library.

| Release | Public Kotlin API | Tools and runtime |
|---|---|---|
| Patch | Preserve source and binary compatibility. Document behavior changes caused by bug fixes in the release notes. | Keep the minimum JDK, Kotlin, and KSP versions. |
| Minor | Package moves, module mergers, and announced API removals can break source or binary compatibility. Other changes preserve binary compatibility for existing calls. | Announce higher minimum versions in a preceding minor release. |
| Major | Previously announced removals and breaking changes are allowed. Identify what to recompile and how to migrate. | Minimum build and runtime versions can change. |

This policy covers public declarations for applications and extension modules. Kotlin `internal` and private declarations, generated implementation details, and APIs marked experimental in KDoc or the guides can change. If you use KSP, align the library and processor versions and regenerate the code.

## Deprecation and migration

**Public API removal** — Keep the API available for at least one minor release after the deprecation announcement. Support can continue for several minor releases. After this period, a minor or major release can remove the API if the removal version was announced in advance.

When announcing a deprecation, mark the declaration with `@Deprecated` and describe the replacement if one exists. Supply `ReplaceWith` when the change can be automated.

**Package moves and module mergers** — In the release notes, list the old and new package names and module coordinates. Show how to update imports and dependencies. Identify which applications and extension modules need to be recompiled.

**Changes to calls** — If a new overload or another change makes a call ambiguous, show how to update the call in the release notes.

**Configuration keys, environment variables, and module coordinates** — Announce the old and new names or coordinates at least one minor release in advance. Include before and after examples in the release notes. Explain what happens if both names are used and when support for the old name ends.

A security issue, a risk of data loss, or the end of support for a required tool can require an earlier change. Explain the exception, affected versions, and required action in the release notes.
