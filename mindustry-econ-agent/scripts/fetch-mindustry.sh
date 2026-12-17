#!/usr/bin/env bash
# Downloads the Mindustry headless server jar the engine harness compiles and runs against.
set -euo pipefail
VERSION="${1:-v160.8}"
DEST="$(cd "$(dirname "$0")/.." && pwd)/libs"
mkdir -p "$DEST"
if [ ! -f "$DEST/server-release.jar" ]; then
  curl -fL -o "$DEST/server-release.jar" "https://github.com/Anuken/Mindustry/releases/download/${VERSION}/server-release.jar"
fi
echo "Mindustry server jar: $DEST/server-release.jar"
