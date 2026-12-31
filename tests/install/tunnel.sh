#!/usr/bin/env bash
# Tests "aether tunnel" on a fresh machine: tests/install/tunnel.sh [image]
# Needs Docker and the controller's archive of ./gradlew dist. The random address is a real one of Cloudflare, which needs no account.
# A name of one's own needs one, so a small program takes the place of Cloudflare's API there.
#
#   OFFLINE=FILE           Without Cloudflare: use this cloudflared, and leave out what needs a real tunnel
#   CERTIFICATES=DIR       Additional certificate authorities (*.crt) the machine should trust
set -euo pipefail
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
dist=$(cd "$here/../../build/dist" && pwd)
image=${1:-ubuntu:24.04}
name=aether-tunnel-test-$$
context=$(mktemp -d)

finish() {
    status=$?
    [ $status = 0 ] || docker exec "$name" journalctl --no-pager -n 40 -u aether-controller -u aether-tunnel || true
    docker rm -f "$name" > /dev/null 2>&1 || true
    rm -rf "$context"
    exit $status
}
trap finish EXIT

step() { printf '\n### %s (%ss)\n' "$*" "$SECONDS"; }
on() { docker exec -i "$name" bash -euo pipefail -c "$1"; }
until_true() {
    local end=$((SECONDS + $1))
    until eval "$2" > /dev/null 2>&1; do
        [ $SECONDS -lt $end ] || { echo "Not reached within $1 s: $2" >&2; return 1; }
        sleep 3
    done
}

step "Installing the controller on $image"
cp "$here/Dockerfile" "$context/"
mkdir "$context/certificates"
[ -z "${CERTIFICATES:-}" ] || cp "$CERTIFICATES"/*.crt "$context/certificates/"
docker build -q ${NETWORK:+--network "$NETWORK"} --build-arg "BASE=$image" -t "aether-install-test:${image//[:\/]/-}" "$context" > /dev/null
docker run -d --name "$name" ${NETWORK:+--network "$NETWORK"} --privileged --cgroupns=private --tmpfs /run --tmpfs /run/lock \
    -v "$dist:/dist:ro" -v "$here/cloudflare-api.py:/cloudflare-api.py:ro" \
    ${OFFLINE:+-v "$OFFLINE:/usr/bin/cloudflared:ro"} "aether-install-test:${image//[:\/]/-}" > /dev/null
until_true 60 "on '[[ \$(systemctl is-system-running) =~ running|degraded ]]'"
on 'mkdir /root/controller && tar -xzf /dist/aether-controller-*.tar.gz -C /root/controller --strip-components 1 && /root/controller/install.sh --advertise 127.0.0.1:7420' \
    | grep "aether tunnel start"
on '! aether tunnel status' | grep "no tunnel"

if [ -z "${OFFLINE:-}" ]; then
    step "A random address, seen from outside"
    on 'aether tunnel start'
    address=$(on 'aether tunnel status' | grep -o 'https://.*')
    echo "$address"
    # A resolver may remember for a while that the new name did not exist, and the next question may reach another resolver.
    # So the first answer is used for everything that follows.
    until_true 180 "curl -4 -fsS --max-time 10 -o /dev/null -w '%{remote_ip}' $address/api/v1/system/health > $context/ip"
    host=${address#https://}
    on "echo '$(cat "$context/ip") $host' >> /etc/hosts"
    outside() { curl -sS --resolve "$host:443:$(cat "$context/ip")" "$@"; }
    [[ $(outside -f "$address/") == *"<html"* ]]
    # Through the address, as from another computer.
    on "aether login --url $address -u admin < /var/lib/aether-controller/initial-admin-password"
    token=$(on "aether --json token create tunnel-test --scope '*' | jq -r .token")
    # The controller sees who the visitor is, not only the tunnel.
    addresses=$(outside -f -H "Authorization: Bearer $token" "$address/api/v1/audit" | jq -r '.items[].ip | select(. != null)' | sort -u)
    [ -n "$addresses" ]
    [[ $addresses != *127.0.0.1* ]]
    # Live events. The connection stays open, so curl always ends with a timeout.
    answer=$(outside --http1.1 --max-time 5 -o /dev/null -D - -H "Authorization: Bearer $token" -H "Connection: Upgrade" -H "Upgrade: websocket" \
        -H "Sec-WebSocket-Version: 13" -H "Sec-WebSocket-Key: $(head -c 16 /dev/urandom | base64)" "$address/api/v1/ws" 2> /dev/null || true)
    grep "101" <<< "$answer"
fi

step "A name of one's own"
on 'command -v python3 > /dev/null || DEBIAN_FRONTEND=noninteractive apt-get install -y -qq python3 > /dev/null 2>&1'
on 'systemd-run --quiet --unit cloudflare-api --property StandardOutput=append:/root/calls python3 /cloudflare-api.py'
# What the sign-in in a browser gives.
on '{ echo "-----BEGIN ARGO TUNNEL TOKEN-----"
      printf "{\"zoneID\":\"zone\",\"accountID\":\"account\",\"apiToken\":\"secret\"}" | base64 -w 64
      echo "-----END ARGO TUNNEL TOKEN-----"; } > /root/cert.pem'
start() { on "TUNNEL_API_URL=http://127.0.0.1:8787 TUNNEL_ORIGIN_CERT=/root/cert.pem AETHER_TUNNEL_TIMEOUT=6 aether tunnel start $1 2>&1" || true; }
start "--hostname nonsense" | grep "must look like"
start "--hostname panel.example.net" | grep "does not belong to the domain"
on '[ ! -e /var/lib/aether-tunnel/panel.example.net.json ]'
# Everything up to the connection, for which Cloudflare would have to know the tunnel.
start "--hostname Panel.example.com" | tee /dev/stderr | grep "does not connect"
on 'grep -x "created aether-panel.example.com" /root/calls && grep -x "routed panel.example.com" /root/calls'
on 'grep -x "AETHER_TUNNEL_ARGUMENTS=run 11111111-2222-4333-8444-555555555555" /etc/aether/tunnel.env'
on 'journalctl -u aether-tunnel -o cat | grep "Starting tunnel tunnelID=11111111-2222-4333-8444-555555555555"'
on '[ "$(stat -c "%U %a" /var/lib/aether-tunnel/panel.example.com.json)" = "aether-tunnel 600" ]'
on '[[ -z "$(find /tmp -name "cert.pem" -o -name "key.json")" ]]'
# A second start asks nothing, and a new machine gets the key of the tunnel that exists.
on ': > /root/calls'
start "--hostname panel.example.com" > /dev/null
on '[ ! -s /root/calls ] && rm /var/lib/aether-tunnel/panel.example.com.json'
start "--hostname panel.example.com" > /dev/null
on 'grep -x token /root/calls && [ -s /var/lib/aether-tunnel/panel.example.com.json ]'
on '! aether tunnel status 2>&1' | grep "not connected"

step "A token"
token=$(printf '{"a":"account","t":"11111111-2222-4333-8444-555555555555","s":"%s"}' "$(head -c 32 /dev/zero | base64)" | base64 -w 0)
on "echo nonsense | aether tunnel start --token 2>&1 || true" | grep "not the token"
on "echo 'sudo cloudflared service install $token' | AETHER_TUNNEL_TIMEOUT=6 aether tunnel start --token 2>&1 || true" | grep "does not connect"
on "[ \"\$(cat /var/lib/aether-tunnel/token)\" = '$token' ] && [ \"\$(stat -c '%U %a' /var/lib/aether-tunnel/token)\" = 'aether-tunnel 600' ]"
on "! grep -F '$token' /etc/aether/tunnel.env && ! pgrep -a cloudflared | grep -F '$token'"
on 'journalctl -u aether-tunnel -o cat | grep "Starting tunnel tunnelID=11111111-2222-4333-8444-555555555555"'

step "Upgrading, and stopping the tunnel"
on '/root/controller/upgrade.sh --no-backup'
[ "$(on 'grep -c "^AETHER_CONTROLLER_SECURITY__TRUSTED_PROXIES=\[127.0.0.1\]$" /etc/aether/controller.env')" = 1 ]
on 'aether tunnel stop'
on '! pgrep cloudflared && ! systemctl is-enabled aether-tunnel'
on 'curl -fsS http://127.0.0.1:7400/api/v1/system/health'
if [ -z "${OFFLINE:-}" ] && outside -f --max-time 10 "$address/api/v1/system/health"; then
    echo "The random address still works" >&2
    exit 1
fi

echo "Passed on $image."
