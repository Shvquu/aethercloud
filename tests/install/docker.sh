#!/usr/bin/env bash
# Starts a controller and a root server from the images aether-controller and aether-node with the compose files.
set -euo pipefail
here=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../deployment/docker" && pwd)
work=$(mktemp -d)
cp "$here"/*.yml "$work/"
cd "$work"

finish() {
    status=$?
    [ $status = 0 ] || { docker compose logs --tail 60; docker compose -f node.compose.yml logs --tail 60; } || true
    docker compose -f node.compose.yml down -v > /dev/null 2>&1 || true
    docker compose down -v > /dev/null 2>&1 || true
    rm -rf "$work"
    exit $status
}
trap finish EXIT

password=$(head -c 24 /dev/urandom | base64 | tr -d '/+=')
printf 'DATABASE_PASSWORD=%s\nADMIN_PASSWORD=%s\nADVERTISE=127.0.0.1:7420\n' "$password" "$password" > .env
docker compose up -d --wait
aether() { docker compose exec -T controller aether --config /tmp/cli.yml "$@"; }
aether login --url http://127.0.0.1:7400 -u admin <<< "$password"
token=$(aether --json root register docker | jq -r .token)
printf 'ENROLL_CONTROLLER=127.0.0.1:7420\nENROLL_TOKEN=%s\n' "$token" >> .env
docker compose -f node.compose.yml up -d
for _ in $(seq 30); do
    status=$(aether --json root list | jq -r '.[0].status')
    [ "$status" != ONLINE ] || break
    sleep 2
done
[ "$status" = ONLINE ]
# Once enrolled, the node does not need the token any more.
docker compose -f node.compose.yml restart
sleep 5
[ "$(docker compose -f node.compose.yml ps --format json | jq -rs '.[0].State')" = running ]
echo "The controller and the node run in containers."
