#!/usr/bin/env bash
# Saves everything a controller needs to one file: database, keys, templates and configuration.
# Usage: backup.sh [directory], by default /var/backups/aether
set -euo pipefail
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/common.sh"
[ "$(id -u)" = 0 ] || fail "Run this as root, for example with sudo"

directory=${1:-/var/backups/aether}
command -v pg_dump > /dev/null || fail "pg_dump is missing. Install postgresql-client in the version of your server"
umask 077
install -d -m 0700 "$directory"
work=$(mktemp -d "$directory/.work.XXXXXX")
trap 'rm -rf "$work"' EXIT

setting() { sed -n "/^database:/,/^[^ #]/s/^  $1: *\"\\{0,1\\}\\([^\" ]*\\).*/\\1/p" "$AETHER_ETC/controller.yml" | head -1; }
url=$(setting url)
secret=$(setting password | sed -n 's/^\${file:\(.*\)}$/\1/p')
if [ -n "$secret" ]; then PGPASSWORD=$(cat "$secret"); else PGPASSWORD=$(setting password); fi
export PGPASSWORD
say "Saving the database"
pg_dump --format=custom --no-owner --username="$(setting username)" --dbname="${url#jdbc:}" --file="$work/database.dump"

say "Saving keys, templates and configuration"
mkdir "$work/data" "$work/etc" "$work/modules"
data=/var/lib/aether-controller
for item in master.key node-tls.p12 templates; do
    [ ! -e "$data/$item" ] || cp -a "$data/$item" "$work/data/"
done
cp -a "$AETHER_ETC"/controller.* "$work/etc/"
[ -z "$secret" ] || cp -a "$secret" "$work/etc/database-password"
cp -a "$AETHER_HOME/modules/." "$work/modules/"
cp "$AETHER_HOME/controller/VERSION" "$work/VERSION"

file=$directory/aether-controller-$(date +%Y%m%d-%H%M%S).tar.gz
tar -czf "$file.part" -C "$work" VERSION database.dump data etc modules
mv "$file.part" "$file"
say "Saved $file ($(du -h "$file" | cut -f1))"
warn "The file contains the master key and passwords. Keep a copy on another machine, in a safe place"
