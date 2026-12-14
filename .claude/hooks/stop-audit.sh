#!/bin/sh
# Stop hook: makes Claude Code run the AGENTS.md stop audit before it ends
# while the controlled development loop runs. Active only with OPENCLUB_LOOP=1.
[ "${OPENCLUB_LOOP:-}" = "1" ] || exit 0

input=$(cat)

# Claude Code sets stop_hook_active when this hook already asked for the audit.
# Then let the session end, so the hook cannot block it forever.
if printf '%s' "$input" | grep -Eq '"stop_hook_active"[[:space:]]*:[[:space:]]*true'; then
  exit 0
fi

echo "Controlled development loop: before you end, run the stop audit in AGENTS.md. If it does not establish an allowed stop condition, select and start the next increment instead." >&2
exit 2
