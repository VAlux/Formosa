#!/usr/bin/env bash
# Builds a Formosa native binary via GraalVM native-image.
#
# Steps:
#   1. Compile to a fat JAR (sbt assembly)
#   2. Run the JAR under the native-image agent to capture reflection/resource
#      configuration that native-image cannot detect statically
#   3. Build the native binary (sbt nativeImage)
#
# The agent output lands in modules/cli/src/main/resources/META-INF/native-image/ which
# native-image picks up automatically on the next build. Commit those files so
# subsequent CI/CD builds skip the agent step.
#
# Usage:
#   ./scripts/build-native.sh            # full build with agent capture
#   ./scripts/build-native.sh --skip-agent  # skip agent, use existing config
set -euo pipefail

SKIP_AGENT=false
for arg in "$@"; do
  [[ "$arg" == "--skip-agent" ]] && SKIP_AGENT=true
done

# Resolve the project root regardless of where this script is called from
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

AGENT_CONFIG_DIR="modules/cli/src/main/resources/META-INF/native-image"
FAT_JAR="modules/cli/target/scala-3.7.2/Formosa-0.1.0-SNAPSHOT-all.jar"
OUTPUT="modules/cli/target/formosa"

# ── Sanity checks ─────────────────────────────────────────────────────────────

if ! command -v native-image &>/dev/null; then
  echo "ERROR: 'native-image' not found on PATH." >&2
  echo "       Make sure GraalVM JDK is active (e.g. 'sdk use java 21.0.2-graal')." >&2
  exit 1
fi

if [[ "$SKIP_AGENT" == false ]] && [[ ! -d examples ]]; then
  echo "ERROR: 'examples/' directory not found — needed for the agent capture run." >&2
  exit 1
fi

# ── Step 1: Fat JAR ───────────────────────────────────────────────────────────

echo "==> [1/3] Building fat JAR..."
sbt cli/assembly

# ── Step 2: Native-image agent ────────────────────────────────────────────────

if [[ "$SKIP_AGENT" == true ]]; then
  echo "==> [2/3] Skipping agent (--skip-agent flag set)."
else
  echo "==> [2/3] Running native-image agent to capture reflection/resource config..."
  mkdir -p "$AGENT_CONFIG_DIR"

  # First pass: parse — exercises config loading (YAML), CLI parsing, markdown
  # parser, logging. Use config-output-dir to create fresh config files.
  java \
    -agentlib:native-image-agent=config-output-dir="$AGENT_CONFIG_DIR" \
    -jar "$FAT_JAR" \
    parse examples/add.md

  # Second pass: help text path — ensures decline's help renderer is reachable.
  # config-merge-dir accumulates into the files written by the first pass.
  java \
    -agentlib:native-image-agent=config-merge-dir="$AGENT_CONFIG_DIR" \
    -jar "$FAT_JAR" \
    --help 2>/dev/null || true

  echo "    Agent config written to $AGENT_CONFIG_DIR"
  echo "    Tip: commit those files to skip the agent step in future builds."
fi

# ── Step 3: Native image ──────────────────────────────────────────────────────

echo "==> [3/3] Building native image (this takes a few minutes)..."
sbt cli/nativeImage

echo ""
echo "Done!  Binary → $ROOT/$OUTPUT"
