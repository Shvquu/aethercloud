#!/usr/bin/env bash
# Restores a file made by backup.sh on this machine, where the controller has been installed. Replaces the current data.
set -euo pipefail
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"
require_root
file=${1:-}
[ -r "$file" ] || { echo "Usage: sudo restore.sh <backup.tar.gz> [--yes]" >&2; exit 2; }
[ -e "$AETHER_HOME/controller" ] || fail "Install the controller first: sudo ./install.sh --no-start"
command -v pg_restore > /dev/null || fail "pg_restore is missing. Install postgresql-client in the version of your server"
if [ "${2:-}" != --yes ]; then
    read -r -p "This replaces the database and keys of the controller on this machine. Continue? [y/N] " answer
    [[ $answer =~ ^[yY] ]] || exit 1
fi

umask 077
work=$(mktemp -d /var/tmp/aether-restore.XXXXXX)
trap 'rm -rf "$work"' EXIT
tar -xzf "$file" -C "$work"
[ -s "$work/database.dump" ] && [ -s "$work/data/master.key" ] || fail "$file is not a complete backup"
pg_restore --no-owner --schema=public --file="$work/database.sql" "$work/database.dump" || fail "The database in $file cannot be read"

running=no
! systemctl is-active --quiet aether-controller || running=yes
say "Stopping the controller"
systemctl stop aether-controller
# The connection of this machine stays; it may have another address and password than the one that was backed up.
setting() { sed -n "/^database:/,/^[^ #]/s/^  $1: *\"\\{0,1\\}\\([^\" ]*\\).*/\\1/p" "$AETHER_ETC/controller.yml" | head -1; }
url=$(setting url)
secret=$(setting password | sed -n 's/^\${file:\(.*\)}$/\1/p')
if [ -n "$secret" ]; then PGPASSWORD=$(cat "$secret"); else PGPASSWORD=$(setting password); fi
export PGPASSWORD
say "Restoring the database"
# Removes the tables and not the schema, which belongs to the administrator of the database before PostgreSQL 15.
cat > "$work/clean.sql" <<'SQL'
SET client_min_messages = warning;
DO $$
DECLARE name text;
BEGIN
    FOR name IN SELECT tablename FROM pg_tables WHERE schemaname = 'public' LOOP
        EXECUTE format('DROP TABLE public.%I CASCADE', name);
    END LOOP;
END $$;
SQL
# All or nothing: if anything fails, the database is as it was.
if ! psql --quiet --username="$(setting username)" --dbname="${url#jdbc:}" -v ON_ERROR_STOP=1 --single-transaction \
    --file="$work/clean.sql" --file="$work/database.sql" > /dev/null; then
    [ $running = no ] || systemctl start aether-controller
    fail "The database was not restored. Nothing has been changed"
fi

say "Restoring keys, templates and modules"
data=/var/lib/aether-controller
for item in master.key node-tls.p12 templates; do
    rm -rf "${data:?}/$item"
    [ ! -e "$work/data/$item" ] || cp -a "$work/data/$item" "$data/"
done
chown -R aether-controller:aether-controller "$data"
for jar in "$work"/modules/*.jar; do
    case $(basename "$jar") in
        aether-cloudflare-*) ;; # Belongs to the installed release.
        *) [ ! -e "$jar" ] || install -m 0644 "$jar" "$AETHER_HOME/modules/" ;;
    esac
done
systemctl enable --quiet --now aether-controller
wait_for 90 runuser -u aether-controller -- env JAVA_HOME="$(java_home 21)" "$AETHER_HOME/controller/bin/aether-controller" --health \
    || fail "The controller does not start. See: journalctl -u aether-controller -n 50"
say "Restored. The old configuration is in the backup, below etc/, if you need settings from it"
