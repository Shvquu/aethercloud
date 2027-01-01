#!/usr/bin/env bash
# Installs, upgrades, backs up and restores AETHER on a fresh machine: tests/install/run.sh [image]
# Needs Docker and the archives of ./gradlew dist. The machine is a container with systemd.
#
#   SOFTWARE=DIR           Use the server jars in DIR (velocity-latest.jar, ...) instead of downloading Velocity
#   PAPER="1.21.11 26.3"   Also start real Paper servers of these versions. With this you accept the Minecraft EULA,
#                          https://aka.ms/MinecraftEULA
#   CERTIFICATES=DIR       Additional certificate authorities (*.crt) the machine should trust
set -euo pipefail
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
dist=$(cd "$here/../../build/dist" && pwd)
image=${1:-ubuntu:24.04}
name=aether-install-test-$$
context=$(mktemp -d)

finish() {
    status=$?
    if [ $status != 0 ]; then
        docker exec "$name" sh -c 'journalctl --no-pager -n 60 -u aether-controller -u aether-node; tail -n 40 /var/lib/aether-node/logs/node.log' || true
    fi
    docker rm -f "$name" > /dev/null 2>&1 || true
    rm -rf "$context"
    exit $status
}
trap finish EXIT

step() { printf '\n### %s (%ss)\n' "$*" "$SECONDS"; }
on() { docker exec -i "$name" bash -euo pipefail -c "$1"; }
until_true() {
    local end=$((SECONDS + $1))
    until on "$2" > /dev/null 2>&1; do
        [ $SECONDS -lt $end ] || { echo "Not reached within $1 s: $2" >&2; return 1; }
        sleep 2
    done
}

step "Starting a machine with $image"
cp "$here/Dockerfile" "$context/"
mkdir "$context/certificates"
[ -z "${CERTIFICATES:-}" ] || cp "$CERTIFICATES"/*.crt "$context/certificates/"
docker build -q --build-arg "BASE=$image" -t "aether-install-test:${image//[:\/]/-}" "$context" > /dev/null
docker run -d --name "$name" --hostname cloud --privileged --cgroupns=private --tmpfs /run --tmpfs /run/lock -v "$dist:/dist:ro" \
    ${SOFTWARE:+-v "$SOFTWARE:/software:ro"} "aether-install-test:${image//[:\/]/-}" > /dev/null
until_true 60 '[[ $(systemctl is-system-running) =~ running|degraded ]]'
# The ZIP archive holds the same files as the tar.gz archives, which the container images are built from.
on 'cd /root && unzip -q /dist/aether-[0-9]*.zip && mv aether-[0-9]*/controller aether-[0-9]*/node .'
# The same addresses as on GitHub, for get.sh.
on 'mkdir -p /releases/latest /releases/download && ln -s /dist /releases/latest/download && ln -s /dist "/releases/download/v$(cat /root/controller/VERSION)"'
# As people run it: through a pipe, from an account that may use sudo.
on 'useradd --create-home owner && echo "owner ALL=(ALL) NOPASSWD: ALL" > /etc/sudoers.d/owner && chmod 0440 /etc/sudoers.d/owner'
get() { docker exec -i -u owner -w /home/owner -e "AETHER_RELEASES=${RELEASES:-file:///releases}" "$name" bash -s -- "$@" < "$here/../../scripts/get.sh"; }

step "Refusing a damaged download"
on 'v=$(cat /root/controller/VERSION) && mkdir -p /damaged/latest/download "/damaged/download/v$v" && cp /dist/SHA256SUMS /damaged/latest/download/ \
    && echo damaged > "/damaged/download/v$v/aether-controller-$v.tar.gz"'
{ RELEASES=file:///damaged get || true; } 2>&1 | tee /dev/stderr | grep -q "checksum is wrong"
on '[ ! -e /opt/aether ]'

step "Installing everything with one command"
get --with-redis --advertise 127.0.0.1:7420
on 'aether login --url http://127.0.0.1:7400 -u admin < /var/lib/aether-controller/initial-admin-password'
until_true 60 '[[ $(aether --json root list | jq -r ".[0].status") == ONLINE ]]'
if [ -n "${SOFTWARE:-}" ]; then
    on 'printf "\nsoftware:\n  local-directory: /software\n" >> /etc/aether/node.yml && systemctl restart aether-node'
fi
get | grep "already installed"

step "Starting a Velocity proxy"
on 'cat > /root/proxy.yml' <<'YAML'
name: Proxy
type: VELOCITY
minecraft-version: latest
min-servers: 1
memory: { min: 256, max: 512 }
YAML
on 'aether proxy group apply /root/proxy.yml'
until_true 180 '[[ $(aether --json proxy list | jq -r ".[0].state") == RUNNING ]]'
if [ -z "${SOFTWARE:-}" ]; then
    on 'aether proxy logs Proxy-1 | grep -i "aether"'
fi

step "Opening its console with screen"
# As someone types it: in a terminal, from an account that may use sudo. Ctrl-C has to be harmless, and Ctrl-A D leaves.
console() {
    docker exec -i -u owner "$name" bash -c '(sleep 5; printf "\003%s\r" "$1"; sleep 3; printf "\001d"; sleep 2) \
        | TERM=xterm-unknown timeout 60 script -qec "stty rows 24 cols 120; sudo aether-node screen Proxy-1" /dev/null' - "$1"
}
until_true 90 '[[ $(aether-node screen) == Proxy-1 ]]'
console aether-screen-test | tee /dev/stderr | grep "detached"
on 'aether proxy logs Proxy-1 | grep "command does not exist"'
on 'aether-node screen | grep -x Proxy-1 && [[ $(aether --json proxy list | jq -r ".[0].state") == RUNNING ]]'

# A real server with a world: it runs, is backed up while it runs, and gets the world of the backup back.
paper() {
    set -euo pipefail
    local version=$1 group=Paper-${1//./-} backup
    local server=$group-1
    running() { until_true "$1" "[[ \$(aether --json server info $server | jq -r .state) == RUNNING ]]"; }
    send() { on "aether server command $server '$1'"; }
    # The server keeps scoreboards in memory until it saves, so an objective shows whether the world was written before it was copied.
    objectives() {
        until_true 30 "aether server command $server 'scoreboard objectives list' && sleep 1 && aether server logs $server | tail -n 4 | grep 'objective(s): .*$1'"
        on "aether server logs $server | grep 'objective(s): ' | tail -n 1"
    }
    on "printf 'name: $group\ntype: PAPER\nminecraft-version: \"$version\"\nmin-servers: 1\npersistent: true\nmemory: { min: 512, max: 1024 }\n' > /root/group.yml && aether group apply /root/group.yml"
    running 300
    # Only the plugin inside of the server knows the ticks per second.
    until_true 60 "aether --json server info $server | jq -e '.stats.tps > 0'"
    send "say AETHER install test"

    send "scoreboard objectives add before_backup dummy"
    objectives before_backup
    on "aether --json backup create $server --note 'install test'" > "$context/backup.json"
    jq -c '.[0] | {state, files, dataBytes, warnings}' "$context/backup.json"
    jq -e '.[0].state == "READY" and .[0].warnings == []' "$context/backup.json" > /dev/null
    backup=$(jq -r '.[0].id' "$context/backup.json")
    until_true 30 "aether server logs $server | grep 'Automatic saving is now enabled'"

    send "scoreboard objectives add after_backup dummy"
    objectives after_backup
    on "aether server stop $server"
    until_true 60 "[[ \$(aether --json server info $server | jq -r .state) == STOPPED ]]"
    on "aether backup restore $backup --yes && aether server start $server"
    running 300
    objectives before_backup | tee "$context/objectives"
    ! grep -q after_backup "$context/objectives"
}

if [ -n "${PAPER:-}" ]; then
    on 'aether settings --accept-eula'
    failed=
    for version in $PAPER; do
        step "Starting, backing up and restoring Paper $version"
        # In the background, because bash ignores errors inside of a function whose result is tested.
        paper "$version" &
        if ! wait $!; then
            failed+=" $version"
            on "aether server logs Paper-${version//./-}-1 | tail -n 40" || true
        fi
        # Makes room for the next one.
        on "aether group delete Paper-${version//./-} --force --yes" || true
    done
    [ -z "$failed" ] || { echo "Failed with Paper$failed" >&2; exit 1; }
fi

step "Upgrading"
on 'cat /proc/$(pgrep -u aether-node -f velocity | head -1)/stat | cut -d" " -f1,22 > /root/before'
on 'cd /root/controller && ./upgrade.sh'
on 'cd /root/node && ./upgrade.sh'
until_true 60 '[[ $(aether --json root list | jq -r ".[0].status") == ONLINE ]]'
on 'cat /proc/$(pgrep -u aether-node -f velocity | head -1)/stat | cut -d" " -f1,22 | diff /root/before -'
echo "The proxy kept running."

step "Updating with one command"
# A newer release: the same files under another number, at the same addresses as on GitHub.
on 'mkdir -p /newer/latest /newer/download/v99.0.0 && cd /newer && ln -s ../download/v99.0.0 latest/download && ln -s /dist "download/v$(cat /root/controller/VERSION)"
    for component in controller node; do
        cp -r "/root/$component" "aether-$component-99.0.0" && echo 99.0.0 > "aether-$component-99.0.0/VERSION"
        tar -czf "latest/download/aether-$component-99.0.0.tar.gz" "aether-$component-99.0.0"
    done
    cd latest/download && sha256sum ./*.tar.gz | sed "s|  \./|  |" > SHA256SUMS'
update() { docker exec -e AETHER_RELEASES=file:///newer "$name" "$@"; }
versions() { on '[[ $(cat /opt/aether/controller/VERSION) == '"$1"' && $(cat /opt/aether/node/VERSION) == '"$1"' ]]'; }
installed=$(on 'cat /root/controller/VERSION')
update aether update --check | grep "Version 99.0.0 is available"
on 'cd /newer/latest/download && mv aether-node-99.0.0.tar.gz whole && echo damaged > aether-node-99.0.0.tar.gz'
! update aether update
versions "$installed"
on 'cd /newer/latest/download && mv whole aether-node-99.0.0.tar.gz'
update aether update
versions 99.0.0
update aether-node update | grep "up to date"
update aether update --to "$installed" --no-backup
versions "$installed"
on '[ -z "$(find /opt/aether -maxdepth 1 -name ".update.??????")" ]'
until_true 60 '[[ $(aether --json root list | jq -r ".[0].status") == ONLINE ]]'
on 'cat /proc/$(pgrep -u aether-node -f velocity | head -1)/stat | cut -d" " -f1,22 | diff /root/before -'
echo "The proxy kept running."

step "Restoring a backup"
on 'aether group list > /dev/null && /root/controller/backup.sh'
on 'aether token create after-backup --scope roots.read > /dev/null'
on 'cd /root/controller && ./restore.sh "$(ls -t /var/backups/aether/* | head -1)" --yes'
until_true 60 '[[ $(aether --json root list | jq -r ".[0].status") == ONLINE ]]'
on '! aether token list | grep after-backup'

step "Restoring a damaged backup"
on 'mkdir /root/damaged && tar -xzf "$(ls -t /var/backups/aether/* | head -1)" -C /root/damaged'
on 'runuser -u postgres -- psql -q -c "CREATE DATABASE damaged"'
on 'runuser -u postgres -- psql -q -d damaged -c "CREATE SCHEMA other; CREATE TYPE other.kind AS ENUM (); CREATE TABLE roots (kind other.kind)"'
on 'runuser -u postgres -- pg_dump --format=custom damaged > /root/damaged/database.dump && tar -czf /root/damaged.tar.gz -C /root/damaged .'
on '! /root/controller/restore.sh /root/damaged.tar.gz --yes'
until_true 60 '[[ $(aether --json root list | jq -r ".[0].status") == ONLINE ]]'
echo "The data is still there."

step "Restarting the machine"
on 'aether --json proxy list | jq -r ".[0].name" > /root/proxy && : > /var/lib/aether-node/logs/node.log'
# systemd shuts down on this signal; the one of "docker stop" only makes it read its configuration again.
docker kill --signal SIGRTMIN+3 "$name" > /dev/null
[ "$(timeout 120 docker wait "$name")" != 137 ]
docker start "$name" > /dev/null
until_true 60 'systemctl is-active aether-controller aether-node'
on 'grep "Stopping all servers" /var/lib/aether-node/logs/node.log && grep "$(cat /root/proxy) is STOPPED" /var/lib/aether-node/logs/node.log'
until_true 120 '[[ $(aether --json proxy list | jq -r ".[0].state") == RUNNING ]]'
echo "The proxy was stopped properly and runs again."

echo "Passed on $image."
