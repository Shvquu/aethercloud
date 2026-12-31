#!/usr/bin/env bash
# Downloads a release and upgrades the controller and the node agent on this machine to it. "aether update" and "aether-node update" run this.
set -euo pipefail
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"

# Below this address, download/v<version>/ has the files of a release, and latest/download/ those of the newest one.
releases=${AETHER_RELEASES:-https://github.com/Shvquu/aethercloud/releases}

usage() {
    cat <<'USAGE'
Usage: update [--check] [--to VERSION] [--no-backup]

  --check        Only show whether there is a newer release
  --to VERSION   Install this release instead of the newest one
  --no-backup    Do not save a backup of the controller first
USAGE
}

check=no version="" options=()
while [ $# -gt 0 ]; do
    case $1 in
        --check) check=yes; shift ;;
        --to) version=${2:?--to needs a version}; version=${version#v}; shift 2 ;;
        --no-backup) options=(--no-backup); shift ;;
        --help | -h) usage; exit 0 ;;
        *) usage >&2; exit 2 ;;
    esac
done

installed=()
for component in controller node; do
    [ ! -r "$AETHER_HOME/$component/VERSION" ] || installed+=("$component")
done
[ ${#installed[@]} -gt 0 ] || fail "Neither the controller nor the node agent is installed on this machine"
[ $check = yes ] || require_root
if ! command -v curl > /dev/null; then
    [ $check = no ] || fail "curl is missing. Install it with: sudo apt-get install curl"
    apt_install ca-certificates curl
fi
download() { curl -fsSL --retry 3 --connect-timeout 15 "$@"; }

chosen=$version
if [ -z "$version" ]; then
    sums=$(download "$releases/latest/download/SHA256SUMS") || fail "$releases can't be reached. Nothing was changed"
    # Not the interface of GitHub for programs, which allows only a few requests per hour.
    version=$(sed -n 's/^.*  aether-controller-\(.*\)\.tar\.gz$/\1/p' <<< "$sums")
fi
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.]+)?$ ]] || fail "No release was found${chosen:+ with the version $chosen} at $releases"

# 1.1.0-rc.1 comes before 1.1.0, which Debian writes with a tilde.
older() { dpkg --compare-versions "${1/-/\~}" lt "${2/-/\~}"; }
outdated=()
for component in "${installed[@]}"; do
    current=$(cat "$AETHER_HOME/$component/VERSION")
    label=$component
    [ "$component" = controller ] || label="node agent"
    if [ "$current" = "$version" ] || { [ -z "$chosen" ] && ! older "$current" "$version"; }; then
        say "The $label is up to date with version $current"
    else
        if [ -n "$chosen" ]; then
            say "The $label has version $current. Chosen version: $version"
        else
            say "The $label has version $current. Version $version is available: $releases/tag/v$version"
        fi
        outdated+=("$component")
    fi
done
if [ $check = yes ] || [ ${#outdated[@]} = 0 ]; then
    exit 0
fi

exec 9> "$AETHER_HOME/.update.lock"
flock -n 9 || fail "Another update is running"
work=$(mktemp -d "$AETHER_HOME/.update.XXXXXX")
trap 'rm -rf "${work:?}"' EXIT

# Everything is there and checked before anything changes.
download -o "$work/SHA256SUMS" "$releases/download/v$version/SHA256SUMS" || fail "Version $version can't be downloaded from $releases. Nothing was changed"
for component in "${outdated[@]}"; do
    file=aether-$component-$version.tar.gz
    say "Downloading $file"
    download -o "$work/$file" "$releases/download/v$version/$file" || fail "$file can't be downloaded. Nothing was changed"
    (cd "$work" && grep -F "  $file" SHA256SUMS | sha256sum --check --status) || fail "$file is damaged: its checksum is not the one in SHA256SUMS. Nothing was changed"
    mkdir "$work/$component"
    tar -xzf "$work/$file" -C "$work/$component" --strip-components=1 --no-same-owner
done
for component in "${outdated[@]}"; do
    if [ "$component" = controller ]; then
        "$work/controller/upgrade.sh" "${options[@]}"
        say "Root servers on other machines are next. Run on each of them: sudo aether-node update"
    else
        "$work/$component/upgrade.sh"
    fi
done
