#!/bin/sh
# Joins the network with AETHER_ENROLL_CONTROLLER and AETHER_ENROLL_TOKEN at the first start, then runs the agent.
set -eu
if [ -n "${AETHER_ENROLL_TOKEN:-}" ] && [ ! -e /var/lib/aether-node/identity.json ]; then
    printf '%s\n' "$AETHER_ENROLL_TOKEN" | /opt/aether/node/bin/aether-node enroll --controller "${AETHER_ENROLL_CONTROLLER:?is missing}" --token
fi
unset AETHER_ENROLL_TOKEN
exec /opt/aether/node/bin/aether-node "${@:-run}"
