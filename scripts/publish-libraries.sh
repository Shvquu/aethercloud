#!/usr/bin/env bash
# Adds the libraries for plugins, modules and other programs to a Maven repository in a directory:
#   scripts/publish-libraries.sh <directory> <version>
# .github/workflows/libraries.yml puts that directory on the branch "maven" and on GitHub Pages.
set -euo pipefail

directory=$(mkdir -p "$1" && cd "$1" && pwd)
version=$2
cd "$(dirname "$0")/.."

if [[ $version == *-SNAPSHOT ]]; then
    # Every build of a snapshot is a set of new files. The last two stay for builds that have just read the older index.
    for library in "$directory"/cloud/aether/*/"$version"; do
        [[ -d $library ]] || continue
        name=$(basename "$(dirname "$library")")
        prefix="$library/$name-${version%-SNAPSHOT}-"
        for pom in $(printf '%s\n' "$prefix"*.pom | sort -V | head -n -2); do
            rm -f "${pom%.pom}"[.-]*
        done
    done
elif compgen -G "$directory/cloud/aether/*/$version" > /dev/null; then
    echo "Version $version is already published, and a release does not change." >&2
    exit 1
fi

./gradlew publishAllPublicationsToDirectoryRepository "-Pversion=$version" "-Paether.libraries=$directory"
cp scripts/libraries.html "$directory/index.html"
# The same address also has the installation with one command.
cp scripts/get.sh "$directory/install.sh"
