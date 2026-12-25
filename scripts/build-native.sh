#!/usr/bin/env bash
# Use --skip-agent in CI. Without it, refresh the committed GraalVM metadata
# from a clean project using only local, model-free commands.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
if ! command -v native-image >/dev/null; then
  echo "Set JAVA_HOME and PATH to a GraalVM JDK with native-image." >&2
  exit 1
fi

case "${1:-}" in
  --skip-agent) ;;
  "")
    sbt cli/assembly
    jar="$ROOT/modules/cli/target/scala-3.7.2/Formosa-0.0.1.5-all.jar"
    config="$ROOT/modules/cli/src/main/resources/META-INF/native-image"
    work="$(mktemp -d)"
    trap 'rm -rf "$work"' EXIT
    (
      cd "$work"
      java -agentlib:native-image-agent=config-output-dir="$config" -jar "$jar" test "$ROOT/examples/calorie-goal.fz"
      java -agentlib:native-image-agent=config-merge-dir="$config" -jar "$jar" parse "$ROOT/examples/calculator.fz"
      # The CLI renders help as a usage diagnostic and exits with status 1.
      java -agentlib:native-image-agent=config-merge-dir="$config" -jar "$jar" --help || test "$?" -eq 1
    )
    ;;
  *) echo "Usage: $0 [--skip-agent]" >&2; exit 1 ;;
esac

sbt cli/nativeImage
echo "Built $ROOT/modules/cli/target/formosa"
