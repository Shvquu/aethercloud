#!/usr/bin/env bash
# Makes the dashboard reachable through a Cloudflare Tunnel, without an open port. "aether tunnel" runs this.
set -euo pipefail
bundle=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
. "$bundle/common.sh"

usage() {
    cat <<'USAGE'
Usage: tunnel start [--hostname NAME | --token]
       tunnel status
       tunnel stop

  start                   Without an account: a random address below trycloudflare.com, which changes with every start
  start --hostname NAME   This name of a domain that you have at Cloudflare. Prints a link to sign in with
  start --token           A tunnel that you created in Cloudflare's dashboard. Asks for its token, or reads it from standard input
USAGE
}

settings=$AETHER_ETC/tunnel.env
data=/var/lib/aether-tunnel
unit=/etc/systemd/system/aether-tunnel.service
# Only for this machine: cloudflared tells here how it is doing. Its own default ports are the ones above.
metrics=127.0.0.1:20240

# A setting of controller.yml: setting <section> <name>
setting() { sed -n "/^$1:/,/^[^ #]/s/^  $2: *\"\\{0,1\\}\\([^\"# ]*\\).*/\\1/p" "$AETHER_ETC/controller.yml" | head -1; }

connected() { curl -fsS --max-time 5 "http://$metrics/ready"; }

# The addresses of the dashboard, one per line.
addresses() {
    local mode name
    mode=$(sed -n 's/^AETHER_TUNNEL_MODE=//p' "$settings")
    name=$(sed -n 's/^AETHER_TUNNEL_HOSTNAME=//p' "$settings")
    case $mode in
        quick) name=$(curl -fsS --max-time 5 "http://$metrics/quicktunnel" 2> /dev/null | sed -n 's/.*"hostname":"\([^"]*\)".*/\1/p') || true ;;
        # Cloudflare tells the tunnel which names it serves.
        token) name=$(curl -fsS --max-time 5 "http://$metrics/config" 2> /dev/null | grep -o '"hostname": *"[^"]*"' | cut -d'"' -f4) || true ;;
    esac
    [ -z "$name" ] || sed 's|^|https://|' <<< "$name"
}

status() {
    # Not "is-active": while it cannot connect, it is started again and again.
    if ! systemctl is-enabled --quiet aether-tunnel 2> /dev/null; then
        say "There is no tunnel. The dashboard can be reached only from this machine. To start one: sudo aether tunnel start"
        return 1
    fi
    connected > /dev/null 2>&1 || { warn "The tunnel is not connected to Cloudflare. See: journalctl -u aether-tunnel -n 30"; return 1; }
    say "The tunnel is connected"
    addresses
}

# Tells the controller to believe the tunnel which address a visitor has. Otherwise all visitors share one limit for sign-ins.
trust_tunnel() {
    local variable=AETHER_CONTROLLER_SECURITY__TRUSTED_PROXIES present
    present=$({ grep "^$variable=" "$AETHER_ETC/controller.env" || true
        sed -n '/^security:/,/^[^ #]/{/^  trusted-proxies:/,/^  [a-z]/p}' "$AETHER_ETC/controller.yml"; } | sed 's/#.*//')
    if [[ $present == *"$host"* || $present == *127.0.0.0/8* ]]; then
        return
    elif [[ $present =~ [0-9] ]]; then
        warn "Add $host to security.trusted-proxies of the controller, so that it sees the addresses of visitors"
        return
    fi
    say "Restarting the controller, so that it sees the addresses of visitors. Servers and players are not affected"
    sed -i "/^$variable=/d" "$AETHER_ETC/controller.env"
    printf '# The Cloudflare Tunnel on this machine.\n%s=[%s]\n' "$variable" "$host" >> "$AETHER_ETC/controller.env"
    systemctl restart aether-controller
    wait_for 90 curl -fsSk --max-time 5 "$origin/api/v1/system/health" || fail "The controller does not start. See: journalctl -u aether-controller -n 50"
}

install_cloudflared() {
    command -v cloudflared > /dev/null && return
    say "Installing cloudflared from the package repository of Cloudflare"
    apt_install ca-certificates curl
    install -d -m 0755 /usr/share/keyrings
    curl -fsSL --retry 3 -o /usr/share/keyrings/cloudflare-public-v2.gpg https://pkg.cloudflare.com/cloudflare-public-v2.gpg \
        || fail "pkg.cloudflare.com can't be reached. Install cloudflared and run this again"
    echo "deb [signed-by=/usr/share/keyrings/cloudflare-public-v2.gpg] https://pkg.cloudflare.com/cloudflared any main" > /etc/apt/sources.list.d/cloudflared.list
    # shellcheck disable=SC2034 # Used by apt_install.
    apt_updated=no
    apt_install cloudflared
}

# Not the configuration that cloudflared would find by itself: that one belongs to other tunnels of this machine.
cloudflare() { HOME=$work cloudflared --config "$work/config.yml" tunnel "$@"; }

# Creates the tunnel and the DNS record for $hostname, and writes the key of the tunnel to $data/$hostname.json.
create_tunnel() {
    local tunnel=aether-$hostname output
    if [ -z "${TUNNEL_ORIGIN_CERT:-}" ]; then
        say "Open the link in a browser on any computer, sign in to Cloudflare and choose the domain that $hostname belongs to"
        cloudflare login || fail "The sign-in at Cloudflare did not work. Nothing was changed there"
        export TUNNEL_ORIGIN_CERT=$work/.cloudflared/cert.pem
    fi
    say "Creating the tunnel $tunnel"
    if ! output=$(cloudflare create --credentials-file "$work/key.json" "$tunnel" 2>&1); then
        # It exists after an earlier attempt, or if this machine was installed anew.
        cloudflare token --credentials-file "$work/key.json" "$tunnel" > /dev/null 2>&1 || fail "Cloudflare did not create the tunnel: $output"
    fi
    output=$(cloudflare route dns "$tunnel" "$hostname" 2>&1) \
        || fail "Cloudflare did not create the DNS record. If $hostname has one already, delete it at Cloudflare or choose another name. The answer was: $output"
    # Cloudflare adds the domain that was chosen at the sign-in to a name that does not belong to it.
    [[ " $output " == *" $hostname "* ]] \
        || fail "$hostname does not belong to the domain you chose at the sign-in. Delete the wrong DNS record at Cloudflare and try again: $output"
    install -m 0600 -o aether-tunnel -g aether-tunnel "$work/key.json" "$data/$hostname.json"
}

# Sets $token.
read_token() {
    if [ -t 0 ]; then
        read -rsp "Token of the tunnel, or the command with it that Cloudflare shows: " token
        echo
    else
        IFS= read -r token || [ -n "$token" ] || fail "There is no token on standard input"
    fi
    token=${token%"${token##*[![:space:]]}"}
    token=${token##* }
    [[ $token =~ ^eyJ[A-Za-z0-9+/=_-]{40,}$ ]] || fail "This is not the token of a tunnel. It begins with eyJ"
}

start() {
    local mode=quick hostname="" arguments="" certificate
    while [ $# -gt 0 ]; do
        case $1 in
            --hostname) mode=hostname; hostname=${2:?--hostname needs a name}; hostname=${hostname,,}; shift 2 ;;
            --token) mode=token; shift ;;
            *) usage >&2; exit 2 ;;
        esac
    done
    [ -z "$hostname" ] || [ $mode = hostname ] || fail "Choose either --hostname or --token"
    [ -z "$hostname" ] || [[ $hostname =~ ^([a-z0-9]([a-z0-9-]*[a-z0-9])?\.)+[a-z]([a-z0-9-]*[a-z0-9])$ ]] || fail "--hostname must look like cloud.example.com"
    require_root
    [ -r "$AETHER_ETC/controller.yml" ] || fail "The controller is not installed on this machine"

    host=$(setting http bind)
    case $host in '' | 0.0.0.0 | ::) host=127.0.0.1 ;; esac
    certificate=$(setting http certificate)
    port=$(setting http port)
    origin=http${certificate:+s}://$host:${port:-7400}
    command -v curl > /dev/null || apt_install ca-certificates curl
    curl -fsSk --max-time 10 "$origin/api/v1/system/health" > /dev/null || fail "The controller does not answer at $origin. See: systemctl status aether-controller"

    # Before anything else that could read standard input.
    [ $mode != token ] || read_token
    install_cloudflared
    create_user aether-tunnel "$data"
    work=$(mktemp -d)
    # It holds the right to change the domain at Cloudflare for a moment.
    trap 'rm -rf "${work:?}"' EXIT
    echo "no-autoupdate: true" > "$work/config.yml"
    install -m 0644 "$work/config.yml" "$data/config.yml"
    case $mode in
        hostname)
            [ -s "$data/$hostname.json" ] || create_tunnel
            arguments="run $(sed -n 's/.*"TunnelID": *"\([^"]*\)".*/\1/p' "$data/$hostname.json")"
            ;;
        token)
            install -m 0600 -o aether-tunnel -g aether-tunnel /dev/null "$data/token"
            printf '%s' "$token" > "$data/token"
            arguments=run
            ;;
    esac
    trust_tunnel

    {
        echo "# Written by \"aether tunnel start\"."
        echo "AETHER_TUNNEL_MODE=$mode"
        echo "AETHER_TUNNEL_HOSTNAME=$hostname"
        echo "AETHER_TUNNEL_ARGUMENTS=$arguments"
        echo "TUNNEL_METRICS=$metrics"
        case $mode in
            hostname) echo "TUNNEL_CRED_FILE=$data/$hostname.json" ;;
            token) echo "TUNNEL_TOKEN_FILE=$data/token" ;;
        esac
        # With a token, Cloudflare tells the tunnel where the dashboard is.
        [ $mode = token ] || echo "TUNNEL_URL=$origin"
        # The connection does not leave this machine, and the certificate has the name for visitors.
        [ -z "$certificate" ] || echo "NO_TLS_VERIFY=true"
    } > "$settings"
    chmod 0644 "$settings"
    install -m 0644 "$bundle/systemd/aether-tunnel.service" "$unit"
    systemctl daemon-reload
    systemctl enable --quiet aether-tunnel
    say "Connecting to Cloudflare"
    systemctl restart aether-tunnel
    if ! wait_for "${AETHER_TUNNEL_TIMEOUT:-60}" connected; then
        journalctl --no-pager -o cat -n 10 -u aether-tunnel >&2 || true
        [ $mode != hostname ] || warn "If you deleted the tunnel at Cloudflare, delete $data/$hostname.json, too, and start again"
        fail "The tunnel does not connect. It keeps trying. This machine needs outgoing connections to port 7844 and 443. To give up: sudo aether tunnel stop"
    fi

    local found
    found=$(addresses)
    if [ $mode = token ]; then
        cat <<DONE

The tunnel is connected. At Cloudflare, it needs a public hostname (published application) with this service:

  $origin

Hostnames it has now: $(tr '\n' ' ' <<< "${found:-none}")
DONE
    else
        printf '\nThe dashboard can be reached at:\n\n  %s\n\n' "$found"
        [ $mode != quick ] || echo "The address can take some minutes to work, and changes with every start. \"aether tunnel status\" shows it. For one that stays, use --hostname."
    fi
    [ ! -e /var/lib/aether-controller/initial-admin-password ] || warn "Everyone with the address can see the sign-in now. Change the first password, then delete /var/lib/aether-controller/initial-admin-password"
}

stop() {
    require_root
    [ -e "$unit" ] || fail "There is no tunnel"
    systemctl disable --quiet --now aether-tunnel
    say "The tunnel is stopped. The dashboard can be reached only from this machine"
    [ -z "$(sed -n 's/^AETHER_TUNNEL_HOSTNAME=//p' "$settings")" ] || echo "    Tunnel and DNS record are still at Cloudflare for the next start. To delete them: https://one.dash.cloudflare.com, Networks"
}

action=${1:-}
[ $# = 0 ] || shift
case $action in
    start) start "$@" ;;
    status) status ;;
    stop) stop ;;
    --help | -h) usage ;;
    *) usage >&2; exit 2 ;;
esac
