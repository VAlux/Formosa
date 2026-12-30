# Milestone 5: module names

Library functions get a prefix, such as `strings.length(name)`. The library can then grow without breaking programs.

**Status: done on 2026-12-30**, on `master` and not yet released. The rules now live in
[current capabilities](../../CAPABILITIES.md#modules). This page keeps the reasoning and what is left to move.

[Back to the roadmap](../../ROADMAP.md)

## The problem before

All imported files shared one namespace. A program that defined `trimString` and imported `std/foundation/string.fz` failed with
`Name conflict: flow 'trimString' ... is already defined`. Two effects followed.

- Every function added to the library could break an existing program.
- Library names carry their type to stay unique, as in `padLeft`, `minLong` and `containsString`. `length` or `split` would
  have been too risky.

Files also couldn't hide anything. Every helper flow in an imported file was visible to the program.

## Decisions

1. **The library chooses the prefix, not the importer.** All programs then read the same way.
   `@import file.fz as name` can follow if two modules ever clash.
2. **`private flow` came with the first version.** Making something private later breaks its users.
3. **Module names are plural**, such as `strings`, `ints` and `files`. Singular names would clash with common inputs, for
   example `text: string`.

## Moving the library

`std/strings.fz` is the first library file with a module name. The rest is open and continues with the
[core library](06-core-library.md).

1. Put new functions only in modules with a name.
2. Leave the existing files unchanged, and mark functions that have a better replacement.
3. Remove the old ones in one announced release. `impact` lists the callers that must change.
