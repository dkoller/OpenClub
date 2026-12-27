#!/usr/bin/env bash
# Starts a throwaway PostgreSQL for the API tests when Docker is not available (for example in an agent's cloud
# session), with the CI credentials, and prints the variables the tests read. Synthetic test data only. Run it as root
# or as postgres. It trusts every local connection, so use it only on a machine of your own.
#
#   dev/test-postgres.sh          start (or reuse) it on localhost:5432, then print the exports
#   dev/test-postgres.sh stop     stop it and delete its data
#
# Use:  eval "$(dev/test-postgres.sh)" && cd apps/api && ./gradlew test --tests '…'
#
# It only ever talks to its own cluster: if another server holds port 5432, it stops with an error instead. The data
# lives under /var/tmp, not in a session scratchpad: the postgres user cannot enter /tmp/claude-* (the 2026-12-23,
# 2026-12-24 and 2026-12-27 runs failed there with "Permission denied").
set -euo pipefail
dir="${OPENCLUB_TEST_PG_DIR:-/var/tmp/openclub-test-pg}"
[[ "$dir" != *[[:space:]]* ]] || { echo "OPENCLUB_TEST_PG_DIR must not contain spaces." >&2; exit 1; }
bin="$(ls -d /usr/lib/postgresql/*/bin 2>/dev/null | sort -V | tail -1)"
[[ -n "$bin" ]] || { echo "No PostgreSQL server found under /usr/lib/postgresql; use 'docker compose up -d postgres'." >&2; exit 1; }
as_postgres() { if [[ "$(id -un)" == postgres ]]; then "$@"; else su postgres -c "$(printf '%q ' "$@")"; fi; }
ours_running() { [[ -f "$dir/data/PG_VERSION" ]] && as_postgres "$bin/pg_ctl" -D "$dir/data" status >/dev/null 2>&1; }

if [[ "${1:-}" == stop ]]; then
  [[ -e "$dir" ]] || exit 0
  [[ -f "$dir/data/PG_VERSION" ]] || { echo "$dir holds no test cluster; not deleting it." >&2; exit 1; }
  if ours_running; then as_postgres "$bin/pg_ctl" -D "$dir/data" -m fast -w stop >&2; fi
  rm -rf "$dir"
  exit 0
fi

if ! ours_running; then
  if "$bin/pg_isready" -q -h localhost -p 5432; then
    echo "Another PostgreSQL answers on localhost:5432; stop it first. This script uses only its own cluster." >&2
    exit 1
  fi
  if [[ ! -d "$dir" ]]; then
    mkdir -m 700 "$dir" && chown postgres "$dir"
  fi
  [[ ! -L "$dir" && "$(stat -c %U "$dir")" == postgres ]] ||
    { echo "$dir is not a directory owned by postgres; run '$0 stop' or remove it." >&2; exit 1; }
  [[ -f "$dir/data/PG_VERSION" ]] || as_postgres "$bin/initdb" -D "$dir/data" -U postgres -A trust >/dev/null
  as_postgres "$bin/pg_ctl" -D "$dir/data" -l "$dir/log" -o "-p 5432 -k $dir" -w start >&2
fi
# The same role and database as CI (.github/workflows/build.yml); skipped when they already exist. Through the
# cluster's own socket, so no other server can be reached.
psql -q -h "$dir" -p 5432 -U postgres -d postgres -v ON_ERROR_STOP=1 >/dev/null <<'SQL'
SELECT 'CREATE ROLE openclub LOGIN SUPERUSER PASSWORD ''openclub_dev''' WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'openclub')\gexec
SELECT 'CREATE DATABASE openclub OWNER openclub' WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'openclub')\gexec
SQL
echo "export DB_URL=jdbc:postgresql://localhost:5432/openclub DB_USER=openclub DB_PASSWORD=openclub_dev"
