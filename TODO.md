# TODO

- [ ] **WASM compilation target via clang**: 
- Add a `--target wasm` flag to the `crystallize` command that compiles each block to a `.wasm` module using `clang --target=wasm32-unknown-unknown --nostdlib` instead of linking a native binary. Block C functions are already free of I/O and external calls, so no changes to the LLM prompt or generated code are needed. Only `CLinker` needs a new code path.
---
