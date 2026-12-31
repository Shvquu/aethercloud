#!/usr/bin/env bash
# Downloads Velocity for VelocityTest: scripts/download-velocity.sh 3.4.0-SNAPSHOT ...
# Prints the value for AETHER_TEST_VELOCITY, and sets it for the following steps of a GitHub workflow.
set -euo pipefail
target=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/build/velocity
mkdir -p "$target"
list=""
for version in "$@"; do
    build=$(curl -fsSL --retry 3 -A "AETHER-CloudSystem/test" "https://fill.papermc.io/v3/projects/velocity/versions/$version/builds/latest")
    file=$target/velocity-$version.jar
    curl -fsSL --retry 3 -A "AETHER-CloudSystem/test" -o "$file" "$(jq -r '.downloads["server:default"].url' <<< "$build")"
    echo "$(jq -r '.downloads["server:default"].checksums.sha256' <<< "$build")  $file" | sha256sum --check --quiet
    list+="${list:+,}${version%-SNAPSHOT}=$file"
done
echo "AETHER_TEST_VELOCITY=$list" | tee -a "${GITHUB_ENV:-/dev/null}"
