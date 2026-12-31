# Functions of the AETHER install scripts. Sourced, not run.
# shellcheck shell=bash

umask 022
AETHER_HOME=/opt/aether
export AETHER_ETC=/etc/aether
KEEP_RELEASES=3

say() { printf '\033[35m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[33mWarning:\033[0m %s\n' "$*" >&2; }
fail() { printf '\033[31mError:\033[0m %s\n' "$*" >&2; exit 1; }

require_root() {
    [ "$(id -u)" = 0 ] || fail "Run this as root, for example with sudo"
    command -v systemctl > /dev/null || fail "systemd is required. For containers, see documentation/INSTALLATION.md"
    command -v apt-get > /dev/null || fail "Only Debian and Ubuntu are supported. On other systems, follow the manual steps in documentation/INSTALLATION.md"
}

apt_updated=no
apt_install() {
    if [ $apt_updated = no ]; then
        apt-get update -qq
        apt_updated=yes
    fi
    DEBIAN_FRONTEND=noninteractive apt-get install -y -qq --no-install-recommends "$@" > /dev/null 2>&1 \
        || fail "Installing $* failed. Try: apt-get install $*"
}

package_available() {
    # Not a pipe into grep -q: that ends early, and with pipefail the interrupted apt-cache counts as a failure.
    [[ $(LC_ALL=C apt-cache policy "$1" 2> /dev/null) == *"Candidate: "[0-9]* ]]
}

# The home directory of an installed Java of exactly this release, or nothing.
java_home() {
    local home
    for home in /usr/lib/jvm/*/ /opt/java/*/; do
        if [ -x "$home/bin/java" ] && grep -qs "^JAVA_VERSION=\"$1[.\"+-]" "$home/release"; then
            echo "${home%/}"
            return
        fi
    done
}

# Installs a Java release from the distribution, or from Eclipse Adoptium where the distribution does not have it.
ensure_java() {
    local release=$1
    [ -n "$(java_home "$release")" ] && return
    say "Installing Java $release"
    if [ $apt_updated = no ]; then
        apt-get update -qq
        apt_updated=yes
    fi
    if package_available "openjdk-$release-jre-headless"; then
        apt_install "openjdk-$release-jre-headless"
    else
        if [ ! -e /etc/apt/sources.list.d/adoptium.list ]; then
            apt_install ca-certificates curl gnupg
            install -d -m 0755 /etc/apt/keyrings
            curl -fsSL https://packages.adoptium.net/artifactory/api/gpg/key/public | gpg --dearmor --yes -o /etc/apt/keyrings/adoptium.gpg \
                || fail "Java $release is not part of this distribution, and packages.adoptium.net can't be reached. Install Java $release and run this again"
            echo "deb [signed-by=/etc/apt/keyrings/adoptium.gpg] https://packages.adoptium.net/artifactory/deb $(. /etc/os-release && echo "$VERSION_CODENAME") main" \
                > /etc/apt/sources.list.d/adoptium.list
            apt_updated=no
        fi
        apt_install "temurin-$release-jre"
    fi
    [ -n "$(java_home "$release")" ] || fail "Java $release was installed but not found below /usr/lib/jvm"
}

# For the consoles of servers in the terminal. The agent works without it.
ensure_screen() {
    command -v screen > /dev/null || (apt_install screen) || warn "Without screen, the consoles of servers can't be opened with aether-node screen"
}

create_user() {
    getent passwd "$1" > /dev/null || useradd --system --user-group --home-dir "$2" --no-create-home --shell /usr/sbin/nologin "$1"
    install -d -m 0700 -o "$1" -g "$1" "$2"
}

# Copies this bundle to a directory of its own and points /opt/aether/<component> to it. Prints nothing; sets $previous.
activate_release() {
    local component=$1 bundle=$2 version target
    version=$(cat "$bundle/VERSION")
    target=$AETHER_HOME/releases/$component-$version-$(date +%Y%m%d%H%M%S)
    # shellcheck disable=SC2034 # Used by the scripts that source this file.
    previous=$(readlink "$AETHER_HOME/$component" || true)
    install -d -m 0755 "$AETHER_HOME" "$AETHER_HOME/releases"
    cp -r "$bundle" "$target"
    chown -R root:root "$target"
    chmod -R u=rwX,go=rX "$target"
    switch_release "$component" "$target"
}

switch_release() {
    ln -sfn "$2" "$AETHER_HOME/.$1.new"
    mv -Tf "$AETHER_HOME/.$1.new" "$AETHER_HOME/$1"
}

remove_old_releases() {
    local current release
    current=$(readlink "$AETHER_HOME/$1")
    # Names end with the date of the installation, but versions differ in length, so sort by age.
    find "$AETHER_HOME/releases" -mindepth 1 -maxdepth 1 -name "$1-*" -printf '%C@ %p\n' | sort -rn | cut -d' ' -f2- | tail -n +$((KEEP_RELEASES + 1)) \
        | while read -r release; do
            [ "$release" = "$current" ] || rm -rf "$release"
        done
}

# Writes the command aether-node. It runs as the agent's own user, so that the agent can read what the command writes. Only an update needs root.
install_node_command() {
    cat > /usr/local/bin/.aether-node.new <<'WRAPPER'
#!/bin/sh
if [ "${1:-}" = update ]; then
    shift
    exec /opt/aether/node/update.sh "$@"
fi
umask 077
set -a
[ ! -r /etc/aether/node.env ] || . /etc/aether/node.env
[ "$(id -u)" != 0 ] || exec runuser -u aether-node -- /opt/aether/node/bin/aether-node "$@"
exec /opt/aether/node/bin/aether-node "$@"
WRAPPER
    chmod 0755 /usr/local/bin/.aether-node.new
    mv -f /usr/local/bin/.aether-node.new /usr/local/bin/aether-node
}

# Waits until a command succeeds: wait_for <seconds> <command...>
wait_for() {
    local end=$((SECONDS + $1))
    shift
    until "$@" > /dev/null 2>&1; do
        [ $SECONDS -lt $end ] || return 1
        sleep 2
    done
}
