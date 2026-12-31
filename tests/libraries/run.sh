#!/usr/bin/env bash
# Publishes the libraries to a directory, and uses them from a project with Gradle and one with Maven.
set -euo pipefail
cd "$(dirname "$0")/../.."

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
libraries="file://$work/repository"

use() {
    echo "== Gradle, $1"
    ./gradlew -p tests/libraries/gradle --project-cache-dir "$work/gradle" -q run "-Plibraries=$libraries" "-Paether=$1" --refresh-dependencies
    echo "== Maven, $1"
    mvn -B -q -f tests/libraries/maven/pom.xml -U compile exec:java "-Dlibraries=$libraries" "-Daether=$1" "-Doutput=$work/maven"
}

version=0.0.1-test
scripts/publish-libraries.sh "$work/repository" "$version"
use "$version"
if scripts/publish-libraries.sh "$work/repository" "$version"; then
    echo "A release was replaced." >&2
    exit 1
fi

for _ in 1 2 3 4; do
    scripts/publish-libraries.sh "$work/repository" 0.0.2-SNAPSHOT
done
builds=$(find "$work/repository/cloud/aether/aether-sdk/0.0.2-SNAPSHOT" -name '*.pom' | wc -l)
[[ $builds == 3 ]] || { echo "$builds builds of the snapshot are kept instead of 3." >&2; exit 1; }
use 0.0.2-SNAPSHOT
[[ -d $work/repository/cloud/aether/aether-sdk/$version ]]
cmp scripts/get.sh "$work/repository/install.sh"
du -sh "$work/repository"
