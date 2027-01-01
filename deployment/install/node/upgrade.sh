#!/usr/bin/env bash
# Upgrades the AETHER node agent to the version in this unpacked release. Running servers keep running.
set -euo pipefail
bundle=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
. "$bundle/common.sh"
[ $# = 0 ] || { echo "Usage: sudo ./upgrade.sh" >&2; exit 2; }

require_root
[ -e "$AETHER_HOME/node" ] || fail "The node agent is not installed on this machine. Use ./install.sh"
ensure_java 21
ensure_screen
from=$(cat "$AETHER_HOME/node/VERSION")
say "Upgrading the node agent from $from to $(cat "$bundle/VERSION")"

restart() {
    install -m 0644 "$AETHER_HOME/node/systemd/aether-node.service" /etc/systemd/system/aether-node.service
    systemctl daemon-reload
    systemctl restart aether-node
}
# Running means that the same process is still there after a while; a broken one ends and is started again.
stable() {
    local pid
    sleep 10
    pid=$(systemctl show -p MainPID --value aether-node)
    [ "$pid" != 0 ] || return 1
    sleep 10
    [ "$pid" = "$(systemctl show -p MainPID --value aether-node)" ]
}

previous=""
activate_release node "$bundle"
if ! systemctl is-active --quiet aether-node; then
    install -m 0644 "$bundle/systemd/aether-node.service" /etc/systemd/system/aether-node.service
    systemctl daemon-reload
    install_node_command
    say "Upgraded. The agent was not running and has not been started"
    exit 0
fi
restart
if stable; then
    install_node_command
    remove_old_releases node
    say "The agent runs version $(cat "$AETHER_HOME/node/VERSION"). Servers get the new AETHER plugins with their next start"
    exit 0
fi
warn "The new version does not keep running, going back to $from"
switch_release node "$previous"
restart
stable || fail "Version $from does not run either. See: journalctl -u aether-node -n 100"
fail "The upgrade was undone, and version $from runs again. The reason is in: journalctl -u aether-node"
