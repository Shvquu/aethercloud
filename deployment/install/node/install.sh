#!/usr/bin/env bash
# Installs the AETHER node agent on Debian or Ubuntu. Run it from the unpacked release.
set -euo pipefail
bundle=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
. "$bundle/common.sh"

usage() {
    cat <<'USAGE'
Usage: sudo ./install.sh [--controller HOST:PORT] [--token-file FILE] [--java "21 25"]

  --controller HOST:PORT   Join the network of this controller and start the agent
  --token-file FILE        File with the enrollment token; without it, the script asks for the token
  --java RELEASES          Java releases to install for the servers (default: "21 25")

Minecraft 1.21 needs Java 21, and Minecraft 26.1 and later needs Java 25.
The dashboard shows address and token when you add a root server.
USAGE
}

controller="" token_file="" java="21 25"
while [ $# -gt 0 ]; do
    case $1 in
        --controller) controller=${2:?--controller needs a value}; shift 2 ;;
        --token-file) token_file=${2:?--token-file needs a value}; shift 2 ;;
        --java) java=${2:?--java needs a value}; shift 2 ;;
        --help | -h) usage; exit 0 ;;
        *) usage >&2; fail "Unknown option: $1" ;;
    esac
done

require_root
[ ! -e "$AETHER_HOME/node" ] || fail "The node agent is already installed. Use ./upgrade.sh"
[ -z "$token_file" ] || [ -r "$token_file" ] || fail "$token_file can't be read"
apt_install ca-certificates
# The agent itself needs Java 21.
for release in $(printf '%s\n' 21 $java | sort -un); do
    ensure_java "$release"
done
create_user aether-node /var/lib/aether-node
install -d -m 0755 "$AETHER_ETC"
if [ ! -e "$AETHER_ETC/node.yml" ]; then
    install -m 0640 -o root -g aether-node "$bundle/config/node.yml" "$AETHER_ETC/node.yml"
fi
if [ ! -e "$AETHER_ETC/node.env" ]; then
    printf '# Environment of the node agent.\nJAVA_HOME=%s\n' "$(java_home 21)" > "$AETHER_ETC/node.env"
    chmod 0644 "$AETHER_ETC/node.env"
fi

say "Installing the AETHER node agent $(cat "$bundle/VERSION")"
activate_release node "$bundle"
ln -sfn node/plugins "$AETHER_HOME/plugins"
# Runs the command line of the agent as its own user, so that it can read what the command writes.
cat > /usr/local/bin/aether-node <<'WRAPPER'
#!/bin/sh
umask 077
set -a
[ ! -r /etc/aether/node.env ] || . /etc/aether/node.env
[ "$(id -u)" != 0 ] || exec runuser -u aether-node -- /opt/aether/node/bin/aether-node "$@"
exec /opt/aether/node/bin/aether-node "$@"
WRAPPER
chmod 0755 /usr/local/bin/aether-node
install -m 0644 "$bundle/systemd/aether-node.service" /etc/systemd/system/aether-node.service
systemctl daemon-reload

if [ -z "$controller" ]; then
    say "Installed. Add a root server in the dashboard and run the command it shows, then: systemctl enable --now aether-node"
    exit 0
fi
if [ -n "$token_file" ]; then
    aether-node enroll --controller "$controller" --token < "$token_file"
else
    aether-node enroll --controller "$controller" --token
fi
systemctl enable --quiet --now aether-node
wait_for 30 grep -qs "Connected" /var/lib/aether-node/logs/node.log || warn "The agent is not connected yet. See: journalctl -u aether-node"
say "The node agent is running"
