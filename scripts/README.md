# Native packages

## Build and verify on Apple Silicon

Use GraalVM JDK 21 with `JAVA_HOME` set and its `bin` first on `PATH`, Xcode Command Line Tools, sbt and a clean Go 1.26.x darwin/arm64 SDK. The packaging script copies the SDK directory, including its license. Point it at an unpacked Go distribution you want to ship.

```sh
export GO_SDK=/absolute/path/to/go
export PATH="$JAVA_HOME/bin:$GO_SDK/bin:$PATH"
./scripts/prepare-z3.sh target/verification/z3
export FORMOSA_Z3_PATH="$PWD/target/verification/z3/bin/z3"
sbt test
./scripts/build-native.sh --skip-agent
./scripts/package-native.sh "$GO_SDK"
./scripts/test-native.sh
```

The solver preparation script downloads the [Z3 5.5.0 Apple Silicon release](https://github.com/Z3Prover/z3/releases/tag/z3-5.5.0), checks its pinned SHA-256 digest and caches the archive in `target/`. Packaging repeats the digest check and extracts only `bin/z3` and `LICENSE.txt` into `toolchains/z3/`. For offline packaging set `FORMOSA_Z3_ARCHIVE` to the absolute path of the same release ZIP. The runtime override `FORMOSA_Z3_PATH` cannot change which solver gets packaged.

The package supports macOS 13.3 and later, the minimum for the pinned Z3 build. The deployment target is set in `build.sbt` and checked by `install.sh` and `test-native.sh`. Update all three together.

To update Z3, set the version, asset name and upstream digest in [prepare-z3.sh](prepare-z3.sh). Confirm that the executable needs only system libraries and run the native smoke test on the target architecture.

The native build produces `modules/cli/target/formosa`. To refresh the committed GraalVM metadata after changing resource loading or reflection, omit `--skip-agent`. Review the generated changes under `modules/cli/src/main/resources/META-INF/native-image/`.

The package step writes `formosa-darwin-arm64.tar.gz`, its `.sha256` file and `install.sh` to `dist/`. The installer reuses a complete installation. If Z3 is missing, rerunning the installer creates a fresh copy alongside the damaged one and switches the CLI symlink after validation.

The smoke test checks checksum rejection for both downloads, incomplete archives, repeated installation and recovery from a missing solver. It installs the embedded agent skill and compares it with [skills/formosa](../skills/formosa/). It runs a proof and a counterexample with only the installed CLI on `PATH`. It also checks solver precedence, the explicit override, parsing and a flow test with an empty Go cache. It uses a temporary home and makes no model requests.

### Optional AnTT checks

The release contains the Formosa proof library. To test it with the experimental external checker, run these commands from the repository root with rustup, stable Rust and a C compiler installed.

```sh
./scripts/prepare-antt.sh
export FORMOSA_ANTT_HOME="$PWD/target/antt"
./scripts/test-native.sh
```

The smoke test always checks loop and recursion proofs, array bounds and rejection of a missing proof file. With `FORMOSA_ANTT_HOME` set it also checks two explicit proofs using the installed CLI. The AnTT executables stay outside the release archive. See the [proof guide](../modules/verifier-antt/README.md) for platform details.

## Publish

Run the [Native release workflow](../.github/workflows/release.yml) manually to download the tested package as a workflow artifact without publishing.

Pushing a new four-part version tag such as `v0.0.1.0` publishes a GitHub Release after the build and smoke test pass. The tag must be annotated, with the release notes as its message. The publish step fails for a lightweight tag. The workflow attaches all files before publishing, which supports [immutable releases](https://docs.github.com/en/code-security/concepts/supply-chain-security/immutable-releases).

Publishing a release through GitHub also triggers a build. This path needs permission to upload assets after publication. Rerunning that event replaces assets of the same names. The README installer follows the latest stable release. The workflow does not perform Apple Developer ID signing or notarization.

## Add a backend or target

The archive keeps `bin/formosa` alongside `toolchains/<tool-id>/`. This layout lets Go run its compiler, assembler and linker from their usual SDK paths. No extraction or SDK download is required at runtime. Keep backend-specific environment settings and tool calls in the backend module. Only the Formosa executable is linked into the user's bin directory.

Build each target on a matching native runner. Add a matrix entry, package the matching SDK, and extend installer detection and smoke tests for that target. Linux x86-64 can reuse the Unix archive layout. Windows will also need executable suffix handling, a Windows installer and verification of platform-specific runtime code.
