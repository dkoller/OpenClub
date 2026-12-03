#!/usr/bin/env bash
# Checks or restores a backup written by backup-demo.sh (docs/deployment/infomaniak-demo.md, "Backups"). The age
# private key is read from standard input, never from the command line, and is never written to disk.
#
#   bash dev/deployment/restore-demo.sh --synthetic-only --check FILE < key
#       Decrypts the backup and restores its database into a throwaway container without network, then reports what
#       it holds. Touches nothing of the running demo, so it is safe on the demo server itself.
#   bash dev/deployment/restore-demo.sh --synthetic-only --fresh FILE < key
#       Restores onto a server without a demo: the env directory, the app database (without sessions, so everyone
#       signs in again) and Rauthy's data. Refuses if the env directory or the demo's volumes already exist.
#       deploy-demo.sh --restore FILE runs this for you.
set -euo pipefail

usage() { echo "Usage: bash dev/deployment/restore-demo.sh --synthetic-only --check|--fresh FILE   (age private key on standard input)" >&2; exit 2; }
[[ $# -eq 3 && "$1" == --synthetic-only && ( "$2" == --check || "$2" == --fresh ) ]] || usage
mode="$2" file="$3"
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../.." && pwd)"
[[ -f "$file" ]] || { echo "$file not found" >&2; exit 1; }
[[ ! -t 0 ]] || { echo "Pipe the age private key on standard input; it is never taken as an argument." >&2; exit 2; }
command -v age >/dev/null || { echo "age is not installed (apt-get install age)" >&2; exit 1; }
command -v docker >/dev/null || { echo "Docker is not installed" >&2; exit 1; }
cfg() { python3 "$here/demo-config.py" get "$1"; }
env_dir="$(cfg envDirectory)"
image="$(sed -n 's/^ *image: *\(postgres:[^ ]*\).*/\1/p' "$root/compose.yaml" | head -1)"

umask 077
work="$(mktemp -d)"
container=""
cleanup() {
  [[ -n "$container" ]] && docker rm -f "$container" >/dev/null 2>&1
  rm -rf -- "$work"
}
trap cleanup EXIT

age -d -i - "$file" | tar -C "$work" -xf - ||
  { echo "Could not decrypt $file: wrong key or damaged file" >&2; exit 1; }
for part in manifest.txt database.dump rauthy-data.tar env.tar; do
  [[ -s "$work/$part" ]] || { echo "The backup lacks $part" >&2; exit 1; }
done
tar -tf "$work/env.tar" | grep -qx './.env' || { echo "The backup's env directory has no .env" >&2; exit 1; }
rauthy_files="$(tar -tf "$work/rauthy-data.tar" | grep -cv '/$' || true)"
[[ "$rauthy_files" -gt 0 ]] || { echo "The backup's Rauthy data is empty" >&2; exit 1; }
value() { sed -n "s/^$1=//p" "$work/manifest.txt"; }

# Waits until PostgreSQL accepts TCP connections inside the container: during the image's first-start setup it
# only listens on its socket, and restoring then would be cut off by the restart that follows.
ready() {
  for _ in {1..60}; do
    "$@" pg_isready -q -h 127.0.0.1 -U openclub -d openclub && return 0
    sleep 1
  done
  echo "PostgreSQL did not start" >&2; return 1
}
report() {
  # One -c per query: psql shows only the last result of a -c holding several.
  local queries=(-c "SELECT 'tables=' || count(*) FROM information_schema.tables WHERE table_schema = 'public'")
  # A query naming a missing table fails even behind a WHERE, so only ask about the tables that exist.
  present() { [[ "$("$@" psql -h 127.0.0.1 -U openclub -d openclub -Atc "SELECT to_regclass('public.$table') IS NOT NULL")" == t ]]; }
  local table
  for table in flyway_schema_history clubs members; do
    present "$@" || continue
    case "$table" in
      flyway_schema_history) queries+=(-c "SELECT 'schema=' || coalesce(max(version::int)::text, 'none') FROM flyway_schema_history WHERE success") ;;
      *) queries+=(-c "SELECT '$table=' || count(*) FROM $table") ;;
    esac
  done
  "$@" psql -h 127.0.0.1 -U openclub -d openclub -At "${queries[@]}"
}
if [[ "$mode" == --check ]]; then
  container="openclub-restore-check-$$"
  docker run -d --name "$container" --network none -e POSTGRES_DB=openclub -e POSTGRES_USER=openclub \
    -e POSTGRES_PASSWORD="$(openssl rand -hex 16)" "$image" >/dev/null
  ready docker exec "$container"
  docker exec -i "$container" pg_restore -h 127.0.0.1 -U openclub -d openclub --no-owner --exit-on-error \
    --single-transaction < "$work/database.dump"
  echo "Backup of $(value created) (project $(value project), commit $(value commit)) decrypts and restores:"
  report docker exec "$container" | sed 's/^/  database /'
  echo "  rauthy files=$rauthy_files"
  echo "  env files=$(tar -tf "$work/env.tar" | grep -cv '/$')"
  exit 0
fi

# --fresh: only onto a server without a demo, so nothing existing can be overwritten.
[[ ! -e "$env_dir" ]] || { echo "$env_dir exists: this server already has a demo. --fresh restores only onto a new server." >&2; exit 1; }
tar -xOf "$work/env.tar" ./.env > "$work/restored.env"
for pair in "OPENCLUB_DEMO_HOST=$(cfg clubHost)" "OPENCLUB_ID_HOST=$(cfg idHost)"; do
  grep -qxF "$pair" "$work/restored.env" ||
    { echo "The backup was made for other hostnames than the config ($pair expected)." >&2; exit 1; }
done
project="${OPENCLUB_DEMO_PROJECT:-$(sed -n 's/^COMPOSE_PROJECT_NAME=//p' "$work/restored.env")}"
for volume in "${project}_postgres_data" "${project}_rauthy_demo_data"; do
  ! docker volume inspect "$volume" >/dev/null 2>&1 ||
    { echo "Volume $volume exists: this server already has demo data. --fresh restores only onto a new server." >&2; exit 1; }
done

mkdir -p -- "$env_dir"
chmod 0700 "$env_dir"
tar --numeric-owner -C "$env_dir" -xf "$work/env.tar"
demo() { bash "$here/demo-compose.sh" "$@"; }
demo up -d --no-deps postgres >/dev/null
ready demo exec -T postgres
demo exec -T postgres pg_restore -h 127.0.0.1 -U openclub -d openclub --no-owner --exit-on-error \
  --single-transaction < "$work/database.dump"
# Sessions and pending logins in the backup could include ones ended after it was taken: everyone signs in again.
demo exec -T postgres psql -q -h 127.0.0.1 -U openclub -d openclub -v ON_ERROR_STOP=1 -c "DO \$\$ BEGIN
  IF to_regclass('public.auth_sessions') IS NOT NULL THEN DELETE FROM auth_sessions; END IF;
  IF to_regclass('public.oidc_login_transactions') IS NOT NULL THEN DELETE FROM oidc_login_transactions; END IF;
END \$\$"
# Compose creates Rauthy's volume (with its labels) without starting Rauthy; then its files go in.
demo create --no-deps rauthy >/dev/null
docker volume inspect "${project}_rauthy_demo_data" >/dev/null
docker run --rm --network none -i -v "${project}_rauthy_demo_data:/target" --entrypoint tar "$image" \
  --numeric-owner -C /target -xf - < "$work/rauthy-data.tar"
echo "Restored the backup of $(value created) into $env_dir and the volumes of project $project:"
report demo exec -T postgres | sed 's/^/  database /'
echo "Next: bash dev/deployment/deploy-demo.sh --synthetic-only (it reuses the restored secrets and data)."
