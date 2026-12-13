#!/usr/bin/env bash
# Refresh after adding Minecraft versions. Pass the client jars for all supported
# versions, e.g. bash scripts/vanilla-assets.sh ~/clients/*-client.jar
# Only names are needed. A pack may target several versions at the same time.
set -euo pipefail
: "${1:?Pass Minecraft client jars}"

index="$(dirname "$0")/../src/main/resources/vanilla-assets.txt.gz"
trap 'rm -f "$index.tmp"' EXIT
for jar in "$@"; do
    unzip -Z1 "$jar" | grep -E '^assets/minecraft/(models/.+\.json|textures/.+\.png)$'
done | LC_ALL=C sort -u | gzip -n -9 > "$index.tmp"
mv "$index.tmp" "$index"
