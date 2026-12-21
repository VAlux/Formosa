# Native packages

## Build and verify on Apple Silicon

Use GraalVM JDK 21 with `JAVA_HOME` set and its `bin` first on `PATH`, Xcode Command Line Tools, sbt and a clean Go 1.26.x darwin/arm64 SDK. The packaging script copies the SDK directory, including its license. Point it at an unpacked Go distribution you want to ship.

```sh
export GO_SDK=/absolute/path/to/go
export PATH="$JAVA_HOME/bin:$GO_SDK/bin:$PATH"
sbt test
./scripts/build-native.sh --skip-agent
./scripts/package-native.sh "$GO_SDK"
./scripts/test-native.sh
```

The native build produces `modules/cli/target/formosa`. To refresh the committed GraalVM metadata after changing resource loading or reflection, omit `--skip-agent`. Review the generated changes under `modules/cli/src/main/resources/META-INF/native-image/`.

The package step writes `formosa-darwin-arm64.tar.gz`, its `.sha256` file and `install.sh` to `dist/`. The smoke test checks checksum rejection, repeated installation, symlink resolution, parsing and a flow test with an empty Go cache and only the installed CLI on `PATH`. It uses a temporary home and makes no model requests.

## Publish

Run the [Native release workflow](../.github/workflows/release.yml) manually to download the tested package as a workflow artifact without publishing.

Pushing a new stable version tag such as `v0.1.0` publishes a GitHub Release after the build and smoke test pass. Use an annotated tag with the release notes as its message. The workflow attaches all files before publishing, which supports [immutable releases](https://docs.github.com/en/code-security/concepts/supply-chain-security/immutable-releases).

Publishing a release through GitHub also triggers a build. This path needs permission to upload assets after publication. Rerunning that event replaces assets of the same names. The README installer follows the latest stable release. The workflow does not perform Apple Developer ID signing or notarization.

## Add a backend or target

The archive keeps `bin/formosa` alongside `toolchains/<backend-id>/`. This layout lets Go run its compiler, assembler and linker from their usual SDK paths. No extraction or SDK download is required at runtime. Keep backend-specific environment settings and tool calls in the backend module. Only the Formosa executable is linked into the user's bin directory.

Build each target on a matching native runner. Add a matrix entry, package the matching SDK, and extend installer detection and smoke tests for that target. Linux x86-64 can reuse the Unix archive layout. Windows will also need executable suffix handling, a Windows installer and verification of platform-specific runtime code.
