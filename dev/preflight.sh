#!/usr/bin/env bash
# Runs, before a push, every CI check that needs no database, browser or Docker: the spec, plan and drift checks,
# Kotlin formatting and static analysis, the frozen-contract check, the generated web types, and the web types and
# unit tests. CI still runs everything; this catches the mistakes that need no CI to find (2026-12-16: a stale plan, an
# unbumped frozen version).
#
#   dev/preflight.sh            compare against origin/main
#   dev/preflight.sh BASE_REF   compare against another base
set -euo pipefail
cd "$(dirname "$0")/.."
base="${1:-origin/main}"
failed=()
step() {
  local name="$1"; shift
  echo "== $name"
  if "$@"; then echo "   ok"; else failed+=("$name"); echo "   FAILED: $name"; fi
}

step "spec test links, requirements and privacy checklists" python3 dev/check-spec-tests.py --no-gaps
step "generated plans are current" python3 dev/spec-plan.py --check
step "spec drift (warnings only)" bash -c "git diff --name-only '$base'...HEAD | python3 dev/check-spec-drift.py"
if command -v java >/dev/null; then
  step "Kotlin formatting and static analysis" bash -c 'cd apps/api && ./gradlew -q --no-daemon ktlintCheck detekt --continue'
else
  echo "== Kotlin formatting and static analysis: skipped (needs Java)"
fi
if python3 -c 'import yaml' 2>/dev/null; then
  step "registered routes match the frozen contract" python3 dev/verify-m1-openapi.py
else
  echo "== frozen contract: skipped (pip install pyyaml)"
fi
if command -v pnpm >/dev/null && [[ -d apps/web/node_modules ]]; then
  if [[ -d dev/api-types/node_modules ]]; then
    step "generated API types are current" bash -c 'cd dev/api-types && pnpm --silent generate && git diff --quiet -- ../../apps/web/src/generated'
  else
    # Without them the contract check below fails with dozens of bare TS2344 errors, so say what is missing.
    step "generated API types are current" bash -c 'echo "   not installed: run pnpm --dir dev/api-types install --frozen-lockfile (the contract check needs its generated types)"; false'
  fi
  step "web types (app and contract)" bash -c 'cd apps/web && pnpm --silent exec tsc --noEmit && pnpm --silent check:contract'
  step "web unit tests" bash -c 'cd apps/web && pnpm --silent test >/dev/null'
else
  echo "== web checks: skipped (first run pnpm install --frozen-lockfile in apps/web and in dev/api-types; npm ci does not work here)"
fi
echo "Not run here: Kotlin tests, browser tests, Docker images (CI runs them)."
if ((${#failed[@]})); then echo "Preflight failed: ${failed[*]}"; exit 1; fi
echo "Preflight passed."
