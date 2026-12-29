#!/usr/bin/env bash
# Runs API test classes against a real PostgreSQL and fails when any of them was skipped, so a missing database or a
# cached Gradle result cannot pass for a green run. Without DB_URL the API tests skip themselves (HttpTestSupport), and
# Gradle reports a skipped class as success; an up-to-date test task reruns nothing. The 2026-12-29 nightly run was
# misled both ways before it found the cause.
#
#   dev/api-test.sh org.openclub.api.auth.SignInHttpTest org.openclub.api.teams.TeamEventHttpTest
#
# Uses DB_URL, DB_USER and DB_PASSWORD when they are set (CI, Docker Compose); otherwise starts or reuses
# dev/test-postgres.sh's throwaway cluster. Prints one line per class: tests, skipped, failures, errors. A subset run
# rewrites apps/api/build/contract-coverage.txt, so run the whole suite before checking operation coverage locally.
set -euo pipefail
(( $# > 0 )) || { echo "usage: dev/api-test.sh <fully qualified test class>..." >&2; exit 2; }
root="$(cd "$(dirname "$0")/.." && pwd)"
# A plain assignment, not eval "$(…)", so a failed start stops here with its own message.
if [[ -z "${DB_URL:-}" ]]; then env_line="$("$root/dev/test-postgres.sh")"; eval "$env_line"; fi
export DB_URL DB_USER DB_PASSWORD
results="$root/apps/api/build/test-results/test"
args=()
for class in "$@"; do
  [[ "$class" =~ ^[A-Za-z0-9_.]+$ ]] || { echo "not a class name: $class" >&2; exit 2; }
  args+=(--tests "$class")
  rm -f "$results/TEST-$class.xml"
done
status=0
(cd "$root/apps/api" && ./gradlew test --rerun "${args[@]}") || status=$?
for class in "$@"; do
  xml="$results/TEST-$class.xml"
  if [[ ! -f "$xml" ]]; then echo "$class: no result (not found or did not run)" >&2; status=1; continue; fi
  counts="$(grep -o -m1 'tests="[0-9]*" skipped="[0-9]*" failures="[0-9]*" errors="[0-9]*"' "$xml" || true)"
  echo "$class: $counts"
  [[ "$counts" == *'skipped="0"'* ]] || { echo "$class: tests were skipped; is PostgreSQL reachable?" >&2; status=1; }
done
exit "$status"
