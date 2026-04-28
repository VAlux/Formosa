# Plan: Generated C Block Prelude And Header Inference

## Summary

Implement compiler-side mitigation for generated C blocks that call standard library functions without declaring the
required headers. Add a compiler-owned block prelude header plus automatic include inference so failures like `strtol`
missing `<stdlib.h>` are handled globally instead of through per-block prompt changes.

The fix applies to both validation-time crystallization and final native linking.

## Key Changes

- Add a small compiler utility for C prelude handling:
  - Infer required standard headers from generated C symbols.
  - Recognize at least:
    - `<stdlib.h>`: `strtol`, `strtoll`, `atoi`, `atol`, `malloc`, `calloc`, `realloc`, `free`, `qsort`, `bsearch`
    - `<ctype.h>`: `isdigit`, `isspace`, `isalpha`, `isalnum`, `tolower`, `toupper`
    - `<string.h>`: `strlen`, `strcmp`, `strncmp`, `strcpy`, `strncpy`, `memcpy`, `memcmp`, `memset`, `strstr`,
      `strchr`, `strrchr`
    - `<stdio.h>`: `snprintf`, `printf`, `fprintf`, `FILE`, `fopen`, `fclose`, `fread`, `fwrite`
  - Strip comments and string literals before symbol scanning to reduce accidental matches.

- Add `formosa_block_prelude.h` generation:
  - Validation writes this header into the temp compile directory.
  - Linking writes this header into `.formosa/build/`.
  - The header includes baseline C headers plus inferred headers and any needed struct/array typedefs.
  - Generated block `.c` files include only `#include "formosa_block_prelude.h"` before the function body.

- Normalize block sources consistently:
  - Keep stripping model-emitted `#include` directives and duplicate typedefs.
  - Replace legacy inline block preambles during linking with `#include "formosa_block_prelude.h"`.
  - Support existing cached block artifacts by normalizing them at link time instead of requiring cache invalidation.

- Update prompt wording once, globally:
  - Mention that standard-library declarations are provided through Formosa's prelude.
  - Keep "no `#include` directives" in the generated output contract.

## Test Plan

- Add unit tests for include inference:
  - `strtol` infers `<stdlib.h>`.
  - `isdigit` infers `<ctype.h>`.
  - `snprintf` infers `<stdio.h>`.
  - String helpers infer `<string.h>`.
  - Symbols inside comments/strings do not affect inference.

- Add crystallization validation tests with mocked LLM output:
  - A block using `strtol` without includes validates successfully.
  - A block using `isdigit` without includes validates successfully.
  - Echoed includes from the model are still stripped.

- Add linker regression tests:
  - Link a program whose block source uses `strtol` and has no `<stdlib.h>` include.
  - Link a program with structs so `types.h`/typedef handling still works with the new prelude.
  - Verify existing runtime provider and flow linking tests still pass.

## Assumptions

- The prelude is for generated blocks only; flow files and provider C keep their existing include behavior.
- No new dependency on `math.h` or `-lm` is added in this pass.
- Cached old block sources remain valid because the linker normalizes them when writing build files.
