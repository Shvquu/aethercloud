#!/usr/bin/env bash
# Upgrades the AETHER controller to the version in this unpacked release. Servers and players are not affected.
set -euo pipefail
bundle=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
. "$bundle/common.sh"

backup=yes
while [ $# -gt 0 ]; do
    case $1 in
        --no-backup) backup=no; shift ;;
        *) echo "Usage: sudo ./upgrade.sh [--no-backup]" >&2; exit 2 ;;
    esac
done

require_root
[ -e "$AETHER_HOME/controller" ] || fail "The controller is not installed on this machine. Use ./install.sh"
ensure_java 21
from=$(cat "$AETHER_HOME/controller/VERSION")
say "Upgrading the controller from $from to $(cat "$bundle/VERSION")"
if [ $backup = yes ]; then
    "$bundle/backup.sh" || fail "The backup failed, so nothing was changed. --no-backup skips it"
fi

# Jars that an earlier release brought along; modules of others in the same directory stay.
old_modules=$(cd "$AETHER_HOME/controller/modules" && ls ./*.jar)
previous=""
activate_release controller "$bundle"
(cd "$AETHER_HOME/modules" && rm -f -- $old_modules)
cp "$AETHER_HOME"/controller/modules/*.jar "$AETHER_HOME/modules/"
install -m 0644 "$bundle/systemd/aether-controller.service" /etc/systemd/system/aether-controller.service
# It takes effect at the next start of the tunnel, because a random address would change with it.
[ ! -e /etc/systemd/system/aether-tunnel.service ] || install -m 0644 "$bundle/systemd/aether-tunnel.service" /etc/systemd/system/aether-tunnel.service
systemctl daemon-reload
systemctl restart aether-controller

healthy() {
    runuser -u aether-controller -- env JAVA_HOME="$(java_home 21)" "$AETHER_HOME/controller/bin/aether-controller" --health
}
if wait_for 90 healthy; then
    remove_old_releases controller
    say "The controller runs version $(cat "$AETHER_HOME/controller/VERSION")"
    exit 0
fi

warn "The new version does not become healthy, going back to $from"
new_modules=$(cd "$AETHER_HOME/controller/modules" && ls ./*.jar)
switch_release controller "$previous"
(cd "$AETHER_HOME/modules" && rm -f -- $new_modules)
cp "$AETHER_HOME"/controller/modules/*.jar "$AETHER_HOME/modules/"
install -m 0644 "$AETHER_HOME/controller/systemd/aether-controller.service" /etc/systemd/system/aether-controller.service
systemctl daemon-reload
systemctl restart aether-controller
wait_for 90 healthy || fail "Version $from does not start either. See: journalctl -u aether-controller -n 100"
fail "The upgrade was undone, and version $from runs again. The reason is in: journalctl -u aether-controller"
