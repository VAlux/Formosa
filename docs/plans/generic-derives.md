# Generic `@derives` Implementation Plan

## Summary

Refactor `@derives` so it is format-aware instead of hardcoded as `json`, while shipping only the existing JSON backend in the first change. The syntax should support encode-only and encode/decode forms:

```md
@derives json as flightSeedDataToJson
@derives json as flightSeedDataToJson, flightSeedDataFromJson
```

Unsupported formats such as `yaml` and `toml` should parse but fail with a clear diagnostic until their runtime codec backend is implemented.

## Key Changes

- Replace `RawJsonDeriveDef` / `jsonDerives` with generic derive definitions carrying:
  - target struct name
  - format token
  - encoder name
  - optional decoder name
- Add a derive format registry with JSON as the only supported format for now:
  - source token: `json`
  - result suffix: `Json`
  - renderer backend: existing JSON C generator
- Update validation:
  - `@derives <format> as <encoder>` generates only an encoder.
  - `@derives <format> as <encoder>, <decoder>` generates both.
  - Decoder result struct is generated only when a decoder exists.
  - Result type name remains format-specific: `FlightJsonResult`, later `FlightYamlResult`.
  - Generated callable conflicts still apply to all supplied names.
  - Unsupported formats produce a semantic parse diagnostic like `Unsupported derive format 'yaml'; supported formats: json`.
- Rename the generated callable model to become format-neutral, for example `GeneratedCallableDef.DerivedEncoder` and `GeneratedCallableDef.DerivedDecoder`, with JSON rendering delegated through the format backend.
- Keep existing JSON behavior and generated C output unchanged except for internal names/refactoring.

## Tests

- Update parser tests for:
  - existing `@derives json as encoder, decoder`
  - new encode-only `@derives json as encoder`
  - unsupported `@derives yaml as encoder, decoder`
  - invalid syntax diagnostics
  - result struct conflict only when a decoder exists
  - generated name conflicts with optional decoder
- Update linker tests:
  - JSON encoder still links and outputs the same string.
  - JSON decoder still validates and reports shape errors.
  - Encode-only derive does not add `StructJsonResult`.
- Update import conflict tests if needed so generic derived callable names still conflict across files.
- Run:
  - `sbt "testOnly ParserSuite LinkerBuiltinSuite ImportResolverSuite"`
  - `sbt test` if the focused suite passes.

## Assumptions

- YAML/TOML runtime encoding and decoding are intentionally out of scope for the first change.
- Template `{{ json value }}` behavior stays JSON-specific and is not part of this generic derive refactor.
- `CAPABILITIES.md` should be updated to describe generic `@derives <format>` with JSON as the currently supported format.
