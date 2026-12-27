#!/usr/bin/env bash
# Requires AdvanceCOMP. Recompress a copy of the shaded jar with Zopfli.
set -euo pipefail

cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
if ! command -v advzip >/dev/null 2>&1; then
  echo "Install AdvanceCOMP and put advzip on PATH to build a release jar." >&2
  exit 1
fi

version="$(sed -n 's/^[[:space:]]*pluginVersion[[:space:]]*=[[:space:]]*//p' gradle.properties | tr -d '[:space:]')"
if [[ -z "$version" ]]; then
  echo "pluginVersion was not found in gradle.properties" >&2
  exit 1
fi

./gradlew build -Poraxen_compiled=true "-PpluginVersion=$version"

jar="oraxen-$version.jar"
mkdir -p build/release
temp_dir="$(mktemp -d build/release/.tmp.XXXXXXXX)"
trap 'rm -rf -- "$temp_dir"' EXIT

cp "build/libs/$jar" "$temp_dir/$jar"
echo "Compressing $jar with Zopfli. This may take a few minutes."
advzip -q -z -4 "$temp_dir/$jar"
advzip -q -t "$temp_dir/$jar"
mv -f "$temp_dir/$jar" "build/release/$jar"
printf 'The Gradle jar is %d bytes. The release jar is %d bytes.\n' \
  "$(wc -c < "build/libs/$jar")" "$(wc -c < "build/release/$jar")"
echo "Saved the release jar to build/release/$jar"
