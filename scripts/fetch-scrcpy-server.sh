#!/usr/bin/env bash
# Download the exact scrcpy server that the app expects.
# The GitHub Actions build runs this logic automatically.
set -euo pipefail

VERSION="5.0.1"
URL="https://github.com/Genymobile/scrcpy/releases/download/v${VERSION}/scrcpy-server-v${VERSION}"
SHA256="764eb6f79811d5211fe9df341120882ba9994c7a61b897d7bf3fb662e53bc536"
DEST="$(cd "$(dirname "$0")/.." && pwd)/app/src/main/assets/scrcpy-server.jar"

mkdir -p "$(dirname "$DEST")"
curl -fL --retry 5 --retry-delay 2 -o "$DEST" "$URL"
echo "${SHA256}  ${DEST}" | sha256sum -c -
echo "Saved scrcpy-server ${VERSION} to ${DEST}"
