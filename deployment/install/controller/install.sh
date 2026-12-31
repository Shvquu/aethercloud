#!/usr/bin/env bash
# Installs the AETHER controller on Debian or Ubuntu. Run it from the unpacked release.
set -euo pipefail
bundle=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
. "$bundle/common.sh"

usage() {
    cat <<'USAGE'
Usage: sudo ./install.sh [options]

  --advertise HOST:PORT      Address under which root servers reach this controller (default: this machine, port 7420)
  --database-url URL         Use an existing PostgreSQL, such as jdbc:postgresql://db.example.com:5432/aether
  --database-user NAME       User for --database-url (default: aether)
  --database-password-file FILE
                             File with the password for --database-url
  --with-redis               Install Redis and use it to pass on events between controllers
  --no-start                 Install without starting the controller
  --help                     Show this help

Without --database-url, PostgreSQL is installed on this machine.
USAGE
}

advertise="" url="" user=aether password_file="" redis=no start=yes
while [ $# -gt 0 ]; do
    case $1 in
        --advertise) advertise=${2:?--advertise needs a value}; shift 2 ;;
        --database-url) url=${2:?--database-url needs a value}; shift 2 ;;
        --database-user) user=${2:?--database-user needs a value}; shift 2 ;;
        --database-password-file) password_file=${2:?--database-password-file needs a value}; shift 2 ;;
        --with-redis) redis=yes; shift ;;
        --no-start) start=no; shift ;;
        --help | -h) usage; exit 0 ;;
        *) usage >&2; fail "Unknown option: $1" ;;
    esac
done

require_root
[ ! -e "$AETHER_HOME/controller" ] || fail "The controller is already installed. Use ./upgrade.sh"
[ -z "$url" ] || [ -r "$password_file" ] || fail "--database-url needs --database-password-file"
[ -z "$advertise" ] || [[ $advertise =~ ^[^[:space:]]+:[0-9]{1,5}$ ]] || fail "--advertise must be host:port"

apt_install ca-certificates iproute2
if [ -z "$advertise" ]; then
    # The address this machine uses for the internet. 192.0.2.1 is an example address, and nothing is sent there.
    address=$(ip -4 route get 192.0.2.1 2> /dev/null | sed -n 's/.* src \([0-9.]*\).*/\1/p' || true)
    advertise=${address:-$(hostname -f)}:7420
fi
ensure_java 21
create_user aether-controller /var/lib/aether-controller
install -d -m 0755 "$AETHER_ETC" "$AETHER_HOME" "$AETHER_HOME/modules"

secret=$AETHER_ETC/database-password
if [ -n "$url" ]; then
    install -m 0640 -o root -g aether-controller "$password_file" "$secret"
else
    say "Setting up PostgreSQL"
    apt_install postgresql
    systemctl enable --quiet --now postgresql
    # From a directory that the account postgres may read, otherwise its programs complain.
    postgres() { (cd / && runuser -u postgres -- "$@"); }
    wait_for 60 postgres pg_isready || fail "PostgreSQL does not start. See: journalctl -u postgresql"
    port=$(postgres psql -tAc 'SHOW port')
    url=jdbc:postgresql://127.0.0.1:$port/aether
    user=aether
    # An earlier attempt may have got this far, so keep what is there.
    [ -s "$secret" ] || (umask 077 && head -c 24 /dev/urandom | base64 | tr '+/' '-_' > "$secret")
    chown root:aether-controller "$secret"
    chmod 0640 "$secret"
    # The password goes through standard input, so it does not show up in the process list.
    {
        echo "SELECT 'CREATE ROLE aether LOGIN' WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'aether') \\gexec"
        echo "ALTER ROLE aether LOGIN PASSWORD '$(cat "$secret")';"
        echo "SELECT 'CREATE DATABASE aether OWNER aether ENCODING ''UTF8'' TEMPLATE template0' WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'aether') \\gexec"
    } | postgres psql -v ON_ERROR_STOP=1 -q
fi

redis_setting=""
if [ $redis = yes ]; then
    say "Setting up Redis"
    apt_install redis-server
    systemctl enable --quiet --now redis-server
    redis_setting=$'\nredis:\n  url: redis://127.0.0.1:6379\n'
fi

say "Installing AETHER $(cat "$bundle/VERSION")"
if [ ! -e "$AETHER_ETC/controller.yml" ]; then
    cat > "$AETHER_ETC/controller.yml" <<CONFIG
# AETHER controller. Every setting is described in documentation/CONFIGURATION.md.
# After a change: sudo systemctl restart aether-controller

# The dashboard and the API. To open them to other machines, put a web server with HTTPS in front,
# or set bind to 0.0.0.0 together with certificate and key.
http:
  bind: 127.0.0.1
  port: 7400

# Root servers connect to this port. It has to be reachable from all of them.
nodes:
  port: 7420
  advertise: $advertise

database:
  url: $url
  username: $user
  password: \${file:$secret}
$redis_setting
CONFIG
    chown root:aether-controller "$AETHER_ETC/controller.yml"
    chmod 0640 "$AETHER_ETC/controller.yml"
fi
if [ ! -e "$AETHER_ETC/controller.env" ]; then
    cat > "$AETHER_ETC/controller.env" <<CONFIG
# Environment of the controller service.
JAVA_HOME=$(java_home 21)
# Memory for large networks: AETHER_CONTROLLER_OPTS=-Xmx2g
CONFIG
    chmod 0644 "$AETHER_ETC/controller.env"
fi

activate_release controller "$bundle"
ln -sfn controller/dashboard "$AETHER_HOME/dashboard"
rm -f "$AETHER_HOME"/modules/aether-cloudflare-*.jar
cp "$AETHER_HOME"/controller/modules/*.jar "$AETHER_HOME/modules/"
ln -sfn "$AETHER_HOME/controller/cli/bin/aether" /usr/local/bin/aether
install -m 0644 "$bundle/systemd/aether-controller.service" /etc/systemd/system/aether-controller.service
systemctl daemon-reload

if [ $start = no ]; then
    say "Installed. Start the controller with: systemctl enable --now aether-controller"
    exit 0
fi
systemctl enable --quiet --now aether-controller
say "Waiting for the controller"
wait_for 90 runuser -u aether-controller -- env JAVA_HOME="$(java_home 21)" "$AETHER_HOME/controller/bin/aether-controller" --health \
    || fail "The controller does not start. See: journalctl -u aether-controller -n 50"

cat <<DONE

AETHER is running.

  Dashboard      http://127.0.0.1:7400 on this machine. From another one:
                 ssh -L 7400:127.0.0.1:7400 $(hostname -f), then open http://localhost:7400
                 Or through Cloudflare, without an open port: sudo aether tunnel start
  Account        admin
  Password       sudo cat /var/lib/aether-controller/initial-admin-password
  Root servers   connect to $advertise. Open this port in your firewall.

Next: change the password, then add your first root server under "Roots".
HTTPS for the dashboard and backups: documentation/INSTALLATION.md
DONE
