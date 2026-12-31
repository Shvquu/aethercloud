#!/usr/bin/env bash
# Stops a release whose version is already published: scripts/check-release.sh <version>
# Others have downloaded that version, and GitHub Packages refuses to replace libraries. release.yml asks before it builds or publishes anything.
# Needs GITHUB_REPOSITORY, GITHUB_ACTOR and GITHUB_TOKEN, as in GitHub Actions.
set -euo pipefail

version=${1:?Usage: scripts/check-release.sh VERSION}
api=${GITHUB_API_URL:-https://api.github.com}
packages=${AETHER_PACKAGES_URL:-https://maven.pkg.github.com}

problem() {
    echo "::error title=Release $version::$1"
    exit 1
}

# Whether something is there. The credentials come from standard input, so that no list of processes shows them.
exists() {
    local status
    status=$(curl -sSL --retry 3 --max-time 60 -o /dev/null -w '%{http_code}' -K - "$1" <<< "user = \"$GITHUB_ACTOR:$GITHUB_TOKEN\"") || status=none
    case $status in
        200) return 0 ;;
        404) return 1 ;;
        *) problem "Cannot find out whether the version is already published: $1 answered with status $status. Nothing was published. Run the workflow again." ;;
    esac
}

next="A published version does not change, also when its tag or release was deleted. Nothing was published now. Use a new version number: git tag vX.Y.Z && git push origin vX.Y.Z"
if exists "$api/repos/$GITHUB_REPOSITORY/releases/tags/v$version"; then
    problem "There is already a release with this version. $next"
fi
if exists "$packages/$GITHUB_REPOSITORY/cloud/aether/aether-common/$version/aether-common-$version.pom"; then
    problem "The libraries of this version are already in GitHub Packages. $next"
fi
echo "Version $version is not published yet."
