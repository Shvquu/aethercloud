#!/usr/bin/env bash
# Installs AETHER on Debian or Ubuntu with one command:
#   curl -fsSL https://shvquu.github.io/aethercloud/install.sh | bash
# It downloads the latest release, checks it, and runs the installers in it. .github/workflows/libraries.yml publishes this file as install.sh.
#
# Everything is in functions, so that a download that was cut off does nothing.
set -euo pipefail

usage() {
    cat <<'USAGE'
Installs AETHER on Debian or Ubuntu.

  curl -fsSL https://shvquu.github.io/aethercloud/install.sh | bash
  curl -fsSL https://shvquu.github.io/aethercloud/install.sh | bash -s -- [options]

Without options, this machine gets the controller with its dashboard and database, and becomes the first root server.

  --controller HOST:PORT   Only make this machine a root server of the controller at this address
  --token TOKEN            Enrollment token for --controller; without it, the script asks for the token
  --controller-only        Install the controller, but do not make this machine a root server
  --advertise HOST:PORT    Address under which other root servers reach this controller (default: this machine, port 7420)
  --with-redis             Install Redis for the controller, too
  --version VERSION        Install this release instead of the latest, such as 1.0.0
  --help                   Show this help

Other options, such as a database of your own: https://github.com/Shvquu/aethercloud/blob/main/documentation/INSTALLATION.md
USAGE
}

say() { printf '\033[35m==>\033[0m %s\n' "$*"; }
fail() { printf '\033[31mError:\033[0m %s\n' "$*" >&2; exit 1; }

download() {
    curl -fsSL --proto-redir '=https' --retry 3 --connect-timeout 20 -o "$work/${1##*/}" "$releases/$1" || fail "$releases/$1 can't be downloaded"
}

# Reads the checksums of the release $version, or of the latest one, and sets $version.
find_release() {
    if [ -n "$version" ]; then
        download "download/v$version/SHA256SUMS"
    else
        # The names in this file contain the version, so this needs neither the API of GitHub nor its limits.
        download latest/download/SHA256SUMS
        version=$(sed -n 's/^[0-9a-f]\{64\}  aether-controller-\([0-9A-Za-z.-]*\)\.tar\.gz$/\1/p' "$work/SHA256SUMS")
        [ -n "$version" ] || fail "The latest release has no version. See https://github.com/Shvquu/aethercloud/releases"
    fi
}

# Downloads and unpacks an archive of the release to $work/<component>.
fetch() {
    local file=aether-$1-$version.tar.gz sum
    say "Downloading $file"
    sum=$(awk -v file="$file" '$2 == file { print $1 }' "$work/SHA256SUMS")
    [ -n "$sum" ] || fail "Release $version has no checksum for $file"
    download "download/v$version/$file"
    echo "$sum  $work/$file" | sha256sum --check --status || fail "$file is damaged: its checksum is wrong. Nothing was installed from it"
    mkdir "$work/$1"
    tar -xzf "$work/$file" -C "$work/$1" --strip-components 1 --no-same-owner
}

# The command line with a session of its own, which ends with this script.
cloud() {
    # shellcheck disable=SC1091
    (. /etc/aether/controller.env && export JAVA_HOME XDG_CONFIG_HOME="$work/config" && /opt/aether/controller/cli/bin/aether --url http://127.0.0.1:7400 "$@")
}

# Registers this machine at the controller that runs on it, and writes the token to $work/token.
register_here() {
    local name password=/var/lib/aether-controller/initial-admin-password options=()
    name=$(hostname -s | tr -cd 'A-Za-z0-9-' | sed 's/^[^A-Za-z0-9]*//' | cut -c 1-32)
    name=${name:-root-1}
    say "Making this machine the root server $name"
    if [ ! -r $password ] || ! cloud login --username admin < $password > /dev/null 2>&1; then
        fail "The first password of the controller is no longer valid. Add a root in the dashboard, then run this again with --controller 127.0.0.1:7420 and its token"
    fi
    [ -z "$advertise" ] || options=(--public-address "${advertise%:*}")
    # The name is taken if an earlier attempt ended after this step. Then a new token does it.
    if cloud --quiet root info "$name" > /dev/null 2>&1; then
        cloud --json root enroll "$name" > "$work/enrollment"
    else
        cloud --json root register "$name" ${options[@]+"${options[@]}"} > "$work/enrollment"
    fi
    sed -n 's/^ *"token" *: *"\([^"]*\)".*/\1/p' "$work/enrollment" > "$work/token"
    cloud logout > /dev/null 2>&1 || true
    [ -s "$work/token" ] || fail "The controller gave no token for this machine. See: journalctl -u aether-controller -n 50"
}

install_node() {
    fetch node
    if [ -s "$work/token" ]; then
        "$work/node/install.sh" --controller "$1" --token-file "$work/token" < /dev/null
    else
        # Standard input is this script, so the question for the token goes to the terminal.
        "$work/node/install.sh" --controller "$1" < /dev/tty
    fi
}

main() {
    local controller="" token="" advertise="" version="" with_node=yes redis=no options=()
    # Another address is for tests and mirrors.
    local releases=${AETHER_RELEASES:-https://github.com/Shvquu/aethercloud/releases}
    local all=("$@")
    while [ $# -gt 0 ]; do
        case $1 in
            --controller) controller=${2:?--controller needs a value}; shift 2 ;;
            --token) token=${2:?--token needs a value}; shift 2 ;;
            --controller-only) with_node=no; shift ;;
            --advertise) advertise=${2:?--advertise needs a value}; shift 2 ;;
            --with-redis) redis=yes; shift ;;
            --version) version=${2:?--version needs a value}; version=${version#v}; shift 2 ;;
            --help | -h) usage; exit 0 ;;
            *) usage >&2; fail "Unknown option: $1" ;;
        esac
    done
    local address='^[^[:space:]]+:[0-9]{1,5}$'
    [ -z "$controller" ] || [[ $controller =~ $address ]] || fail "--controller must be host:port"
    [ -z "$advertise" ] || [[ $advertise =~ $address ]] || fail "--advertise must be host:port"
    [ -z "$version" ] || [[ $version =~ ^[0-9A-Za-z.-]+$ ]] || fail "--version must look like 1.0.0"
    if [ -n "$controller" ]; then
        [ "$with_node$advertise$redis" = yesno ] || fail "--controller-only, --advertise and --with-redis are for a new controller, not for a root server that joins one"
        [ -n "$token" ] || { : < /dev/tty; } 2> /dev/null || fail "Without a terminal, --controller needs --token"
    else
        [ -z "$token" ] || fail "--token needs --controller"
    fi

    [ "$(uname -s)" = Linux ] && command -v apt-get > /dev/null && command -v systemctl > /dev/null \
        || fail "This needs Debian or Ubuntu with systemd. For Docker and other systems: https://github.com/Shvquu/aethercloud/blob/main/documentation/INSTALLATION.md"
    if [ "$(id -u)" != 0 ]; then
        command -v sudo > /dev/null || fail "Run this as root"
        say "Administrator rights are needed; sudo may ask for your password"
        # The script came through a pipe and is not a file, so sudo gets its functions.
        exec sudo ${AETHER_RELEASES:+"AETHER_RELEASES=$AETHER_RELEASES"} bash -c "set -euo pipefail; $(declare -f); main \"\$@\"" aether-install ${all[@]+"${all[@]}"}
    fi

    if [ -e /opt/aether/node ] && { [ -n "$controller" ] || [ -e /opt/aether/controller ]; } || { [ $with_node = no ] && [ -e /opt/aether/controller ]; }; then
        say "AETHER is already installed on this machine, and nothing was changed."
        echo "    To upgrade it: https://github.com/Shvquu/aethercloud/blob/main/documentation/INSTALLATION.md#upgrades"
        exit 0
    fi

    umask 077
    work=$(mktemp -d)
    trap 'rm -rf "$work"' EXIT
    # An agent must not be newer than its controller.
    if [ -z "$controller$version" ] && [ -e /opt/aether/controller ]; then
        version=$(cat /opt/aether/controller/VERSION)
    fi
    find_release

    if [ -n "$controller" ]; then
        [ -z "$token" ] || printf '%s\n' "$token" > "$work/token"
        install_node "$controller"
        exit 0
    fi

    if [ ! -e /opt/aether/controller ]; then
        fetch controller
        [ -z "$advertise" ] || options+=(--advertise "$advertise")
        [ $redis = no ] || options+=(--with-redis)
        # Its last message explains the next steps for a controller alone; the one below takes its place.
        "$work/controller/install.sh" ${options[@]+"${options[@]}"} < /dev/null | sed '/^AETHER is running/,$d'
    fi
    if [ $with_node = yes ] && [ ! -e /opt/aether/node ]; then
        register_here
        install_node 127.0.0.1:7420
    fi

    local next="create your first servers and a proxy"
    [ -e /opt/aether/node ] || next="add your first root server"
    local tunnel=""
    # Release 1.0.0 does not have it.
    [ ! -e /opt/aether/controller/tunnel.sh ] || tunnel=$'\n                 Or through Cloudflare, without an open port: sudo aether tunnel start'
    advertise=$(sed -n 's/^  advertise: *//p' /etc/aether/controller.yml)
    cat <<DONE

AETHER $version is running.

  Dashboard      http://127.0.0.1:7400 on this machine. From another one:
                 ssh -L 7400:127.0.0.1:7400 ${SUDO_USER:-root}@${advertise%:*}, then open http://localhost:7400$tunnel
  Account        admin
  Password       sudo cat /var/lib/aether-controller/initial-admin-password
  Root servers   join at $advertise. Open this port in your firewall if you want to add more machines.

Next: change the password, accept the Minecraft EULA under Settings, and $next.
https://github.com/Shvquu/aethercloud/blob/main/documentation/INSTALLATION.md
DONE
}

main "$@"
