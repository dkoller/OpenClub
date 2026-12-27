#!/usr/bin/env bash
# Starts a throwaway PostgreSQL for the API tests when Docker is not available (for example in an agent's cloud
# session), with the CI credentials, and prints the variables the tests read. Synthetic test data only.
#
#   dev/test-postgres.sh          start (or reuse) it on localhost:5432, then print the exports
#   dev/test-postgres.sh stop     stop it and delete its data
#
# Use:  eval "$(dev/test-postgres.sh)" && cd apps/api && ./gradlew test --tests '…'
#
# The data lives under /var/tmp, not in a session scratchpad: the postgres user cannot enter /tmp/claude-* (2026-12-23,
# 2026-12-24 and 2026-12-27 runs failed there with "Permission denied").
set -euo pipefail
dir="${OPENCLUB_TEST_PG_DIR:-/var/tmp/openclub-test-pg}"
bin="$(ls -d /usr/lib/postgresql/*/bin 2>/dev/null | sort -V | tail -1)"
[[ -n "$bin" ]] || { echo "No PostgreSQL server found under /usr/lib/postgresql; use 'docker compose up -d postgres'." >&2; exit 1; }
as_postgres() { if [[ "$(id -un)" == postgres ]]; then "$@"; else su postgres -c "$(printf '%q ' "$@")"; fi; }

if [[ "${1:-}" == stop ]]; then
  [[ -d "$dir/data" ]] && as_postgres "$bin/pg_ctl" -D "$dir/data" -m fast stop >&2 || true
  rm -rf "$dir"
  exit 0
fi

if ! pg_isready -q -h localhost -p 5432 2>/dev/null; then
  if [[ ! -d "$dir/data" ]]; then
    mkdir -p "$dir" && chown postgres "$dir"
    as_postgres "$bin/initdb" -D "$dir/data" -U postgres -A trust >/dev/null
  fi
  as_postgres "$bin/pg_ctl" -D "$dir/data" -l "$dir/log" -o "-p 5432 -k $dir" -w start >&2
fi
# The same role and database as CI (.github/workflows/build.yml); skipped when they already exist.
psql -q -h localhost -U postgres -d postgres -v ON_ERROR_STOP=1 >/dev/null <<'SQL'
SELECT 'CREATE ROLE openclub LOGIN SUPERUSER PASSWORD ''openclub_dev''' WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'openclub')\gexec
SELECT 'CREATE DATABASE openclub OWNER openclub' WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'openclub')\gexec
SQL
echo "export DB_URL=jdbc:postgresql://localhost:5432/openclub DB_USER=openclub DB_PASSWORD=openclub_dev"
