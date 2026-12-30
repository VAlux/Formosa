# Milestone 5: module names

Library functions get a prefix, such as `strings.length(name)`. The library can then grow without breaking programs.

**Done** 2026-12-30, unreleased. See `CAPABILITIES.md` for the rules as built. Blocks were replaced by flows in the meantime, so
`private block`, `implement` and block digests no longer apply. `strings.length` is a pure builtin.

**Needs** the name lookup from [milestone 1](01-type-checker.md). [Back to the roadmap](../../ROADMAP.md)

## The problem today

All imported files share one namespace. A program that defines `trimString` and imports `std/foundation/string.fz` fails with
`Name conflict: flow 'trimString' ... is already defined`. Two effects follow.

- Every function added to the library can break an existing program.
- Library names carry their type to stay unique, as in `padLeft`, `minLong` and `containsString`. `length` or `split` would be
  too risky.

Files also can't hide anything. Every helper flow in an imported file is visible to the program.

## The language

A library file names itself. Importing it needs nothing new.

```fz
@module strings

block length(text: string) -> int
  Return the number of Unicode characters in ${text}.
```

```fz
@import std/strings.fz

flow fits(name: string) -> ok: bool
  ok = strings.length(name) <= 20
```

| Topic | Rule |
| --- | --- |
| Files without `@module` | Work exactly as today, including their shared names |
| What gets a prefix | Flows, blocks, builtins, structs, enums and constants: `files.Stat`, `files.read(path)` |
| Inside the module | Its own names need no prefix |
| Imports of imports | A program sees only the modules it imports itself, plus those that an unnamed file such as `std/foundation.fz` collects |
| A local value with the same name | The local value wins. The error for `strings.length(x)` then says that `strings` is a local value here |
| Two modules with one name | An error that names both files |
| Private helpers | `private flow` and `private block` are visible only in their file |

**Use plural module names** such as `strings`, `ints` and `files`. Singular names would clash with common inputs, for example
`text: string`.

## Design

- The parser already reads `strings.length(name)` as a method call. `NameResolver` decides whether `strings` is a value or a
  module, before the type checker runs. Types with a prefix need a small grammar change.
- The full name, such as `strings.length`, identifies a declaration in the checker, reports, `impact`, `--flow` and
  `implement strings.length=file.go`.
- **Generated Go joins both parts**, as in `strings_length`. All blocks link into one Go package, so short names would clash there.
  The name comes from the library file alone, so its stored code is the same in every program.
- The full name is part of a block's digest. Files without `@module` keep their digests.

## Moving the library

1. Put new functions only in modules with a name.
2. Leave the existing files unchanged, and mark functions that have a better replacement.
3. Remove the old ones in one announced release. `impact` lists the callers that must change.

## Order of work

| Step | Change | Size |
| --- | --- | --- |
| 1 | `@module`, and prefixed calls, types and constants | M |
| 2 | Names in reports, `impact`, `implement` and generated Go | S |
| 3 | `private` | S |
| 4 | Editor grammar, documentation and the agent skill | S |

## Checks

- A program that defines its own `length` can import `std/strings.fz`.
- Two modules that both contain a block named `length` link into one program.
- Adding a function to a module can't break any program that imports it.
- All existing examples build unchanged with the same digests.

## Decisions

Both recommendations were followed.

1. **Should the library or the importer choose the prefix?** I recommend the library. All programs then read the same way, and
   stored blocks don't depend on who imports them. `@import file.fz as name` can follow if two modules ever clash.
2. **Is `private` needed now?** I recommend yes. Making something private later breaks its users.
