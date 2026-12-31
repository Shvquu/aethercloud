#!/usr/bin/env bash
# Publishes the libraries of the checked out source to the branch "maven":
#   scripts/push-libraries.sh <version>
# The branch holds all published versions in a single commit without history. Otherwise every clone would download every snapshot ever built.
set -euo pipefail
cd "$(dirname "$0")/.."

version=$1
branch=refs/heads/maven
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

for attempt in 1 2 3; do
    directory=$work/$attempt
    mkdir "$directory"
    current=$(git ls-remote origin "$branch" | cut -f1)
    if [[ -n $current ]]; then
        git fetch --quiet --depth 1 origin "$current"
        git archive "$current" | tar -x -C "$directory"
    fi

    scripts/publish-libraries.sh "$directory" "$version"

    export GIT_INDEX_FILE=$work/index-$attempt
    git --work-tree="$directory" add --all --force "$directory"
    commit=$(git commit-tree "$(git write-tree)" -m "AETHER $version")
    unset GIT_INDEX_FILE
    # Refused when the branch has changed in the meantime, so that no version of another run is lost.
    if git push "--force-with-lease=$branch:$current" origin "$commit:$branch"; then
        exit 0
    fi
done
echo "The branch changed during each of three attempts." >&2
exit 1
