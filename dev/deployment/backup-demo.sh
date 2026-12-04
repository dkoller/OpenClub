#!/usr/bin/env bash
# Encrypted backup of the one-host SYNTHETIC demo (docs/deployment/infomaniak-demo.md, "Backups"):
#
#   bash dev/deployment/backup-demo.sh --synthetic-only
#
# Writes one file, <backup.directory>/openclub-demo-<UTC time>.tar.age, encrypted with age to backup.recipient from
# the demo config (a public key; the private key stays off the server). It holds everything a fresh server needs:
# the app database (pg_dump), Rauthy's data (Rauthy is stopped for a few seconds so the copy is consistent) and the
# private env directory with the generated secrets. Unencrypted parts exist only in a private temporary directory
# that is removed on exit. Copy the file off the server. Check it with restore-demo.sh --check.
set -euo pipefail

[[ $# -eq 1 && "$1" == --synthetic-only ]] ||
  { echo "Usage: bash dev/deployment/backup-demo.sh --synthetic-only   (settings: OPENCLUB_DEMO_CONFIG or /etc/openclub/demo.yaml)" >&2; exit 2; }
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
cfg() { python3 "$here/demo-config.py" get "$1"; }
env_dir="$(cfg envDirectory)" directory="$(cfg backupDirectory)" recipient="$(cfg backupRecipient)"
[[ -n "$recipient" ]] || { echo "Set backup.directory and backup.recipient in the demo config first" >&2; exit 2; }
command -v age >/dev/null || { echo "age is not installed (apt-get install age, or rerun deploy-demo.sh)" >&2; exit 1; }
[[ -f "$env_dir/.env" ]] || { echo "$env_dir/.env not found; nothing to back up" >&2; exit 1; }
demo() { bash "$here/demo-compose.sh" "$@"; }
project="${OPENCLUB_DEMO_PROJECT:-$(sed -n 's/^COMPOSE_PROJECT_NAME=//p' "$env_dir/.env")}"
postgres="$(demo ps -q postgres)"
[[ -n "$postgres" ]] || { echo "The demo database is not running (demo-compose.sh ps)" >&2; exit 1; }
image="$(docker inspect -f '{{.Config.Image}}' "$postgres")"

umask 077
# Only a directory of the backups' own: one this script creates, or one that is already private. Never chmod an
# existing shared directory such as /var/backups or / (independent review 2026-12-04).
if [[ -e "$directory" ]]; then
  [[ -d "$directory" && "$(stat -c '%u %a' "$directory")" == "$(id -u) 700" ]] ||
    { echo "$directory exists and is not a private backup directory (owner $(id -un), mode 700); use a new one such as /var/backups/openclub" >&2; exit 1; }
else
  mkdir -p -- "$directory"
  chmod 0700 "$directory"
fi
work="$(mktemp -d "$directory/.work.XXXXXX")"
rauthy_stopped=false
cleanup() {
  [[ "$rauthy_stopped" == true ]] && demo start rauthy >/dev/null 2>&1
  rm -rf -- "$work"
}
trap cleanup EXIT

stamp="$(date -u +%Y%m%dT%H%M%SZ)"
mkdir "$work/backup"
demo exec -T postgres pg_dump -U openclub -d openclub --format=custom --no-owner > "$work/backup/database.dump"
[[ -s "$work/backup/database.dump" ]] || { echo "pg_dump wrote nothing" >&2; exit 1; }

# Rauthy keeps its database in files; copy them while it is stopped so they are consistent.
rauthy_stopped=true
demo stop rauthy >/dev/null
docker run --rm --network none -v "${project}_rauthy_demo_data:/source:ro" --entrypoint tar "$image" \
  --numeric-owner -C /source -cf - . > "$work/backup/rauthy-data.tar"
demo start rauthy >/dev/null
rauthy_stopped=false

tar --numeric-owner -C "$env_dir" -cf "$work/backup/env.tar" .
{
  echo "created=$stamp"
  echo "project=$project"
  echo "commit=$(git -C "$root" rev-parse --short=12 HEAD 2>/dev/null || echo unknown)"
  echo "schema=$(demo exec -T postgres psql -U openclub -d openclub -Atc \
    "SELECT coalesce(max(version::int)::text, 'none') FROM flyway_schema_history WHERE success" 2>/dev/null || echo none)"
} > "$work/backup/manifest.txt"

target="$directory/openclub-demo-$stamp.tar.age"
tar -C "$work/backup" -cf - manifest.txt database.dump rauthy-data.tar env.tar | age -r "$recipient" -o "$target.partial"
mv -f -- "$target.partial" "$target"
echo "Backup written: $target ($(du -h "$target" | cut -f1)). Copy it off this server; check it with restore-demo.sh --check."
